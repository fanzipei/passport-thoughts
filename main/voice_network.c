#include "voice_network.h"

#include <stdio.h>
#include <string.h>
#include <time.h>

#include "esp_crt_bundle.h"
#include "esp_event.h"
#include "esp_log.h"
#include "esp_netif_sntp.h"
#include "esp_websocket_client.h"
#include "esp_wifi.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "nvs.h"

typedef enum { APPLY, FORGET, GOT_IP, DROP_IP, WS_UP, WS_DOWN } event_kind_t;
typedef struct {
    event_kind_t kind;
    voice_network_config_t config;
    uint32_t ipv4;
    uint8_t reason;
} network_event_t;

static const char *TAG = "voice_network";
static QueueHandle_t events;
static SemaphoreHandle_t ws_lock;
static esp_websocket_client_handle_t socket_client;
static voice_network_receive_t receiver;
static portMUX_TYPE state_lock = portMUX_INITIALIZER_UNLOCKED;
static voice_network_status_t current;
static voice_network_config_t settings;
static bool wifi_initialized, wifi_started, services_ready, sync_started;
static esp_netif_t *station;
static bool candidate, want_connection;
static unsigned reconnect_attempts;
static TickType_t reconnect_at, join_deadline;
static uint8_t frame[VOICE_PACKET_MAX];
static size_t frame_size;

static void publish(voice_network_state_t state, uint32_t ipv4, uint8_t reason)
{
    portENTER_CRITICAL(&state_lock);
    current = (voice_network_status_t){state, ipv4, reason};
    portEXIT_CRITICAL(&state_lock);
}

voice_network_status_t voice_network_status(void)
{
    portENTER_CRITICAL(&state_lock);
    voice_network_status_t result = current;
    portEXIT_CRITICAL(&state_lock);
    return result;
}

static bool post(const network_event_t *event)
{
    return events && xQueueSend(events, event, 0) == pdTRUE;
}

static void wifi_event(void *arg, esp_event_base_t base, int32_t id, void *data)
{
    (void)arg;
    if (base == IP_EVENT && id == IP_EVENT_STA_GOT_IP) {
        const ip_event_got_ip_t *ip = data;
        const network_event_t event = {.kind = GOT_IP, .ipv4 = ip->ip_info.ip.addr};
        post(&event);
    }
    if (base == WIFI_EVENT && id == WIFI_EVENT_STA_DISCONNECTED) {
        const wifi_event_sta_disconnected_t *disconnected = data;
        const network_event_t event = {.kind = DROP_IP, .reason = disconnected->reason};
        post(&event);
    }
}

static void websocket_event(void *arg, esp_event_base_t base, int32_t id, void *data)
{
    (void)arg;
    (void)base;
    if (id == WEBSOCKET_EVENT_CONNECTED || id == WEBSOCKET_EVENT_DISCONNECTED) {
        frame_size = 0;
        const network_event_t event = {.kind = id == WEBSOCKET_EVENT_CONNECTED ? WS_UP : WS_DOWN};
        post(&event);
    } else if (id == WEBSOCKET_EVENT_DATA) {
        const esp_websocket_event_data_t *message = data;
        if (message->op_code != 2 && message->op_code != 0) return;
        if (!message->payload_offset) frame_size = 0;
        if (message->payload_len < 3 || message->payload_len > sizeof(frame) ||
            (size_t)message->payload_offset != frame_size || message->data_len > sizeof(frame) - frame_size) return;
        memcpy(frame + frame_size, message->data_ptr, message->data_len);
        frame_size += message->data_len;
        if (frame_size == message->payload_len &&
            !receiver(frame, frame_size)) {
            ESP_LOGW(TAG, "Gateway packet queue full");
        }
    }
}

static void close_gateway(void)
{
    xSemaphoreTake(ws_lock, portMAX_DELAY);
    if (socket_client) {
        esp_websocket_client_destroy(socket_client);
        socket_client = NULL;
    }
    xSemaphoreGive(ws_lock);
}

static void start_gateway(void)
{
    if (!settings.gateway[0] || socket_client) return;
    if (!sync_started) {
        esp_sntp_config_t config = ESP_NETIF_SNTP_DEFAULT_CONFIG_MULTIPLE(
            2, ESP_SNTP_SERVER_LIST("ntp.aliyun.com", "pool.ntp.org"));
        sync_started = esp_netif_sntp_init(&config) == ESP_OK;
    }
    if (time(NULL) < 1700000000) return;

    char headers[128];
    snprintf(headers, sizeof(headers), "Authorization: Bearer %s\r\n", settings.token);
    const esp_websocket_client_config_t config = {
        .uri = settings.gateway, .headers = headers,
        .crt_bundle_attach = esp_crt_bundle_attach,
        .buffer_size = 512, .task_stack = 6144, .network_timeout_ms = 6000,
        .reconnect_timeout_ms = 8000, .ping_interval_sec = 20,
    };
    xSemaphoreTake(ws_lock, portMAX_DELAY);
    socket_client = esp_websocket_client_init(&config);
    memset(headers, 0, sizeof(headers));
    if (socket_client &&
        (esp_websocket_register_events(socket_client, WEBSOCKET_EVENT_ANY, websocket_event, NULL) != ESP_OK ||
         esp_websocket_client_start(socket_client) != ESP_OK)) {
        esp_websocket_client_destroy(socket_client);
        socket_client = NULL;
    }
    xSemaphoreGive(ws_lock);
}

bool voice_network_send(const uint8_t *packet, size_t length)
{
    if (!ws_lock || xSemaphoreTake(ws_lock, pdMS_TO_TICKS(100)) != pdTRUE) return false;
    bool sent = socket_client && esp_websocket_client_is_connected(socket_client) &&
                esp_websocket_client_send_bin(socket_client, (const char *)packet, length,
                                              pdMS_TO_TICKS(500)) == length;
    xSemaphoreGive(ws_lock);
    return sent;
}

static bool load_settings(voice_network_config_t *config)
{
    nvs_handle_t handle;
    if (nvs_open("passport_voice", NVS_READONLY, &handle) != ESP_OK) return false;
    size_t size = sizeof(*config);
    bool ok = nvs_get_blob(handle, "network", config, &size) == ESP_OK && size == sizeof(*config);
    nvs_close(handle);
    return ok;
}

static bool save_settings(const voice_network_config_t *config)
{
    nvs_handle_t handle;
    if (nvs_open("passport_voice", NVS_READWRITE, &handle) != ESP_OK) return false;
    esp_err_t error = config ? nvs_set_blob(handle, "network", config, sizeof(*config))
                             : nvs_erase_key(handle, "network");
    if (!config && error == ESP_ERR_NVS_NOT_FOUND) error = ESP_OK;
    if (error == ESP_OK) error = nvs_commit(handle);
    nvs_close(handle);
    return error == ESP_OK;
}

static bool init_wifi(void)
{
    if (!services_ready) {
        esp_err_t err = esp_netif_init();
        if (err != ESP_OK && err != ESP_ERR_INVALID_STATE) return false;
        err = esp_event_loop_create_default();
        if (err != ESP_OK && err != ESP_ERR_INVALID_STATE) return false;
        if (!station) station = esp_netif_create_default_wifi_sta();
        if (!station) return false;
        if (esp_event_handler_register(WIFI_EVENT, WIFI_EVENT_STA_DISCONNECTED, wifi_event, NULL) != ESP_OK)
            return false;
        if (esp_event_handler_register(IP_EVENT, IP_EVENT_STA_GOT_IP, wifi_event, NULL) != ESP_OK) {
            esp_event_handler_unregister(WIFI_EVENT, WIFI_EVENT_STA_DISCONNECTED, wifi_event);
            return false;
        }
        services_ready = true;
    }
    if (!wifi_initialized) {
        wifi_init_config_t init = WIFI_INIT_CONFIG_DEFAULT();
        if (esp_wifi_init(&init) != ESP_OK) return false;
        wifi_initialized = true;
    }
    return esp_wifi_set_storage(WIFI_STORAGE_RAM) == ESP_OK &&
           esp_wifi_set_mode(WIFI_MODE_STA) == ESP_OK;
}

static void stop_wifi(void)
{
    close_gateway();
    want_connection = false;
    join_deadline = reconnect_at = 0;
    if (wifi_started) {
        esp_wifi_stop();
        wifi_started = false;
    }
}

static void join(void)
{
    stop_wifi();
    wifi_config_t config = {0};
    memcpy(config.sta.ssid, settings.ssid, strnlen(settings.ssid, sizeof(config.sta.ssid)));
    memcpy(config.sta.password, settings.password, strnlen(settings.password, sizeof(config.sta.password)));
    config.sta.threshold.authmode = settings.password[0] ? WIFI_AUTH_WPA2_PSK : WIFI_AUTH_OPEN;
    bool ready = init_wifi() && esp_wifi_set_config(WIFI_IF_STA, &config) == ESP_OK;
    memset(&config, 0, sizeof(config));
    if (ready) wifi_started = esp_wifi_start() == ESP_OK;
    if (!wifi_started || esp_wifi_connect() != ESP_OK) {
        stop_wifi();
        publish(VOICE_NET_FAILED, 0, 0);
        return;
    }
    want_connection = true;
    reconnect_attempts = 0;
    join_deadline = xTaskGetTickCount() + pdMS_TO_TICKS(25000);
    publish(VOICE_NET_JOINING, 0, 0);
}

static void network_task(void *arg)
{
    (void)arg;
    if (load_settings(&settings) && settings.ssid[0]) join();
    for (;;) {
        network_event_t event;
        if (xQueueReceive(events, &event, pdMS_TO_TICKS(250)) == pdTRUE) {
            const voice_network_status_t before = voice_network_status();
            switch (event.kind) {
            case APPLY:
                settings = event.config;
                memset(&event.config, 0, sizeof(event.config));
                candidate = true;
                join();
                break;
            case FORGET:
                stop_wifi();
                memset(&settings, 0, sizeof(settings));
                candidate = false;
                publish(save_settings(NULL) ? VOICE_NET_OFF : VOICE_NET_FAILED, 0, 0);
                break;
            case GOT_IP:
                if (!want_connection) break;
                reconnect_at = join_deadline = 0;
                reconnect_attempts = 0;
                if (candidate && !save_settings(&settings)) {
                    stop_wifi();
                    publish(VOICE_NET_FAILED, 0, 0);
                    break;
                }
                candidate = false;
                publish(VOICE_NET_WIFI, event.ipv4, 0);
                break;
            case DROP_IP:
                if (!want_connection) break;
                close_gateway();
                if (++reconnect_attempts <= 3) {
                    reconnect_at = xTaskGetTickCount() + pdMS_TO_TICKS(1000);
                    if (!join_deadline) join_deadline = reconnect_at + pdMS_TO_TICKS(25000);
                    publish(VOICE_NET_JOINING, 0, event.reason);
                } else {
                    stop_wifi();
                    publish(VOICE_NET_FAILED, 0, event.reason);
                }
                break;
            case WS_UP:
                if (before.state == VOICE_NET_WIFI) publish(VOICE_NET_CLOUD, before.ipv4, 0);
                break;
            case WS_DOWN:
                if (before.state == VOICE_NET_CLOUD) publish(VOICE_NET_WIFI, before.ipv4, 0);
                break;
            }
        }
        const TickType_t now = xTaskGetTickCount();
        if (reconnect_at && (int32_t)(now - reconnect_at) >= 0) {
            reconnect_at = 0;
            if (esp_wifi_connect() != ESP_OK) {
                stop_wifi();
                publish(VOICE_NET_FAILED, 0, 0);
            }
        }
        if (join_deadline && (int32_t)(now - join_deadline) >= 0) {
            stop_wifi();
            publish(VOICE_NET_FAILED, 0, 0);
        }
        if (voice_network_status().state == VOICE_NET_WIFI) start_gateway();
    }
}

bool voice_network_start(voice_network_receive_t receive)
{
    receiver = receive;
    events = xQueueCreate(8, sizeof(network_event_t));
    ws_lock = xSemaphoreCreateMutex();
    if (events && ws_lock &&
        xTaskCreate(network_task, "voice_network", 5120, NULL, 4, NULL) == pdPASS) return true;
    if (events) vQueueDelete(events);
    if (ws_lock) vSemaphoreDelete(ws_lock);
    events = NULL;
    ws_lock = NULL;
    return false;
}

bool voice_network_apply(const voice_network_config_t *config)
{
    const network_event_t event = {.kind = APPLY, .config = *config};
    return post(&event);
}

bool voice_network_forget(void)
{
    const network_event_t event = {.kind = FORGET};
    return post(&event);
}
