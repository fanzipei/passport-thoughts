#include <stdatomic.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "bsp_audio.h"
#include "bsp_battery.h"
#include "bsp_button.h"
#include "bsp_display.h"
#include "bsp_i2c.h"
#include "bsp_pins.h"
#include "driver/usb_serial_jtag.h"
#include "esp_log.h"
#include "esp_attr.h"
#include "esp_pm.h"
#include "esp_random.h"
#include "esp_sleep.h"
#include "esp_system.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/task.h"
#include "host/ble_hs.h"
#include "host/ble_sm.h"
#include "host/util/util.h"
#include "lvgl.h"
#include "miniz.h"
#include "nimble/nimble_port.h"
#include "nvs_flash.h"
#include "nvs.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"
#include "voice_network.h"
#include "voice_pixels.h"
#include "thought_store.h"
#include "thought_backup.h"
#include "thought_offline.h"
#include "reminder_tone.h"
#include <time.h>
#include <sys/time.h>
#include "screen_idle.h"
#include "thought_battery.h"
#include "checklist_layout.h"
#include "power_policy.h"
#include "native_text_layout.h"

LV_FONT_DECLARE(passport_menu_20);
LV_FONT_DECLARE(passport_text_19);

#define PAGE_W (BSP_LCD_W - 24)
#define PAGE_H (BSP_LCD_H - 88)
#define PAGE_STRIDE ((PAGE_W + 7) / 8)
#define PAGE_BYTES (PAGE_STRIDE * PAGE_H)
#define PAGE_GRAY_BYTES (PAGE_W * PAGE_H / 4)
#define PAGE_X 12
#define PAGE_Y 58
// Native pages have their own geometry; legacy bitmap framing stays unchanged.
#define NATIVE_PAGE_Y (PAGE_Y - 24)
#define NATIVE_PAGE_H (PAGE_H + 32)
#define WIRE_MAX 244
#define SCREEN_BRIGHTNESS POWER_SCREEN_BRIGHTNESS
#define SCREEN_OFF_MS POWER_SCREEN_OFF_MS
#define DEEP_SLEEP_AFTER_OFF_MS POWER_DEEP_SLEEP_AFTER_OFF_MS
#define TRANSFER_IDLE_TIMEOUT_MS 15000
#define BLE_NONE UINT16_MAX
#define AUDIO_SAMPLES 256
#define AUDIO_CHUNKS 750
#define THOUGHT_AUDIO_CHUNKS 1875
#define AUDIO_REPLAY_FRAMES 64
#define REPLY_TIMEOUT_MS 150000
#define PAGE_SLOTS 3
#define FOLLOW_HINT 255
#define FOLLOW_TOP 36
#define FOLLOW_STEP 62
#define PAGE_FOLLOW 1u
#define PAGE_PREFETCH 2u
#define PAGE_LOCAL_PICK 4u
#define PAGE_THOUGHT_LIBRARY 8u
#define PAGE_THOUGHT_DECK 16u
#define PAGE_WIDE 32u
#define PAGE_GRAY 64u
#define PAGE_CHECKLIST 128u
#define WIDE_W (BSP_LCD_W - 8)
#define WIDE_H (BSP_LCD_H - 16)
#define WIDE_X 4
#define WIDE_Y 8
#define WIDE_BYTES (WIDE_W * WIDE_H / 8)
#define THOUGHT_LIST_STEP 46
#define THOUGHT_PAGE_Y ((BSP_LCD_H - PAGE_H) / 2)

_Static_assert(PAGE_W == 216 && PAGE_H == 232, "PC page dimensions must match the board");
_Static_assert(WIDE_W == 232 && WIDE_H == 304, "Android wide page dimensions must match the board");

static const char *TAG = "voice_qa";
static const char *NAME = "Passport Voice";
#define UUID(part) BLE_UUID128_INIT(0x39,0xf5,0x7c,0x79,0x96,0x2e,0xf3,0xa8,0xdb,0x41,0xfe,0x95,part,0x00,0x82,0xaa)
static const ble_uuid128_t service_uuid = UUID(1);
static const ble_uuid128_t rx_uuid = UUID(2);
static const ble_uuid128_t tx_uuid = UUID(3);

typedef struct { uint8_t key, action; } key_event_t;
typedef struct { uint16_t len; bool ble; uint8_t data[WIRE_MAX]; } packet_t;
static QueueHandle_t keys, packets;
static TaskHandle_t app_task;
static atomic_bool ble_stopping;
static atomic_uint connection = BLE_NONE, link_epoch, passkey;
static atomic_bool subscribed, authenticated;
static uint16_t tx_handle;
static uint8_t addr_type;
static lv_obj_t *screen, *heading, *status_label, *message, *picture, *footer, *battery, *clock_label;
static lv_obj_t *offline_viewport, *offline_content, *offline_title;
static lv_obj_t *offline_rows[THOUGHT_CHECKLIST_LIMIT];
static uint8_t offline_row_count;
static lv_obj_t *phone_indicator;
static lv_obj_t *battery_icon, *battery_level, *battery_bolt;
static int battery_percent = -1;
static bool battery_powered;
typedef struct {
    uint8_t index, total, flags, rows, items, done_items, checklist_step, continued_items;
    uint16_t checklist_token;
    bool valid, checklist_header;
} page_meta_t;
static uint8_t page_data[PAGE_SLOTS][PAGE_GRAY_BYTES];
#define NATIVE_TEXT_MAX 2110
static char native_text_data[NATIVE_TEXT_MAX + 1];
static char native_page_text[NATIVE_TEXT_MAX + 1];
static uint16_t incoming_text_size;
static bool incoming_native;
static page_meta_t cache[PAGE_SLOTS];
static page_meta_t incoming;
static voice_page_decoder_t decoder;
static unsigned incoming_slot;
static unsigned active_image;
static bool page_visible, page_gray, native_text_page;
static uint16_t request_id;
static uint16_t sequence;
static uint16_t audio_chunks;
static uint8_t page_index, total, selected;
static uint8_t keys_down, keys_held, wake_keys;
static bool local_pick;
static bool research_phone, research_landscape;
static bool thought_phone, thought_menu, confirm_delete;
static uint8_t checklist_items, checklist_selected, checklist_action;
static uint8_t checklist_done_items, checklist_step, checklist_continued_items;
static uint16_t checklist_token;
static bool checklist_mode, checklist_menu, checklist_header;
static int8_t checklist_marker = -1;
static uint8_t thought_choice;
static TickType_t ok_pressed_at;
static uint8_t research_view, research_rows;
static uint8_t encoding;
static bool follow_view, recording, waiting, receiving, audio_ready;
static bool cloud_route;
static voice_network_config_t provisioning;
static uint8_t field_size[4], fields_received;
static uint16_t provision_id, wifi_query;
static bool wifi_query_active;
static voice_network_status_t last_report;
static TickType_t deadline;
static const char *status = "Connect with the Android app";
static int16_t pcm[AUDIO_SAMPLES];
static struct { uint8_t size; uint8_t data[AUDIO_SAMPLES / 2 + 2]; } audio_replay[AUDIO_REPLAY_FRAMES];
static uint16_t audio_replay_id;
static bool thought_storage, file_recording;
static bool backup_available, backup_receiving;
static uint16_t backup_id;
static uint8_t backup_index, backup_count;
static bool offline_sending, offline_loaded;
static uint16_t offline_request;
static uint32_t offline_operation;
static TickType_t offline_retry_at;
static int16_t clock_offset;
static time_t clock_minute = -1, alarm_checked;
static RTC_DATA_ATTR struct {
    time_t alarm_checked;
    int16_t clock_offset;
    uint8_t page_index;
    bool shutting_down;
    uint32_t sleep_entries, gpio_wakes, other_wakes;
    uint32_t light_gpio_wakes;
    uint32_t last_wakeup, last_light_wakeup;
    uint8_t last_reset;
    int16_t last_key_mv, last_light_key_mv;
} standby_state;
#define CLOCK_VALID_SINCE 1704067200
static int sync_slot = -1;
static uint64_t sync_id;
static size_t sync_size, sync_offset;
static TickType_t sync_at;
static TickType_t offline_notice_until;
static TickType_t ring_started;
static uint32_t ring_sample;
static uint8_t ring_volume;
static bool ringing;
static screen_idle_level_t screen_level = SCREEN_IDLE_BRIGHT;
static TickType_t sleep_idle_since;
static esp_pm_lock_handle_t lit_screen_lock;
// Both the application and LVGL access this state with the LVGL mutex held.
static enum { FRAME_IDLE, FRAME_WAITING, FRAME_READY } wake_frame;
typedef enum {
    WAKE_BOOT, WAKE_DARK, WAKE_REFRESH, WAKE_PANEL,
    WAKE_BACKLIGHT, WAKE_BRIGHT, WAKE_DEEP_SLEEP,
    STOP_BLE, STOP_CONTROLLER, STOP_BUTTON, STOP_AUDIO, STOP_I2C, STOP_DISPLAY,
} wake_stage_t;
// RTC no-init retains the last wake stage through a warm reset while USB
// logging is unavailable. A cold power-on starts a new observation.
#define WAKE_TRACE_MAGIC 0x57414b37u
static RTC_NOINIT_ATTR struct {
    uint32_t magic, boots, dark_presses, gpio_light, gpio_deep, visible;
    uint32_t light_exits, deep_attempts, deep_starts, dark_transitions;
    wake_stage_t stage, stage_before_reset;
    esp_reset_reason_t reset;
    esp_err_t display_error;
} wake_trace;
// Set only by the IDLE-task light-sleep exit callback. The application task must
// restore the display itself: automatic light sleep never re-enters app_main().
static volatile uint32_t light_key_causes;

static void wake_frame_rendered(lv_event_t *event)
{
    (void)event;
    if (wake_frame == FRAME_WAITING) wake_frame = FRAME_READY;
}

static void set_screen_level(screen_idle_level_t level)
{
    if (level == screen_level) return;
    if (!bsp_lvgl_lock(100)) return;
    lv_display_t *display = lv_obj_get_display(screen);
    lv_timer_t *refresh = lv_display_get_refr_timer(display);
    if (level == SCREEN_IDLE_OFF) {
        esp_err_t off = bsp_display_backlight(0);
        if (off != ESP_OK) {
            wake_trace.display_error = off;
            bsp_lvgl_unlock();
            return;
        }
        bsp_display_set_enabled(false);
        lv_display_enable_invalidation(display, false);
        if (refresh) lv_timer_pause(refresh);
        sleep_idle_since = xTaskGetTickCount();
        if (lit_screen_lock) esp_pm_lock_release(lit_screen_lock);
        wake_trace.dark_transitions++;
        wake_trace.stage = WAKE_DARK;
    } else {
        if (wake_frame == FRAME_IDLE) {
            if (lit_screen_lock) esp_pm_lock_acquire(lit_screen_lock);
            wake_frame = FRAME_WAITING;
            wake_trace.stage = WAKE_REFRESH;
            // Render on the LVGL task's stack. The panel and backlight stay
            // dark until that task has prepared the frame.
            lv_display_enable_invalidation(display, true);
            lv_timer_resume(refresh);
            lv_obj_invalidate(screen);
            lv_timer_ready(refresh);
        }
        if (wake_frame != FRAME_READY) {
            bsp_lvgl_unlock();
            return;
        }
        wake_frame = FRAME_IDLE;
        wake_trace.stage = WAKE_PANEL;
        esp_err_t error = bsp_display_set_enabled(true);
        if (error == ESP_OK) {
            wake_trace.stage = WAKE_BACKLIGHT;
            error = bsp_display_backlight(SCREEN_BRIGHTNESS);
        }
        if (error != ESP_OK) {
            wake_trace.display_error = error;
            bsp_display_set_enabled(false);
            lv_display_enable_invalidation(display, false);
            if (refresh) lv_timer_pause(refresh);
            if (lit_screen_lock) esp_pm_lock_release(lit_screen_lock);
            bsp_lvgl_unlock();
            return;
        }
        if (refresh) {
            lv_timer_set_period(refresh, POWER_SCREEN_REFRESH_MS);
            lv_timer_resume(refresh);
        }
        wake_trace.stage = WAKE_BRIGHT;
        wake_trace.visible++;
    }
    screen_level = level;
    ESP_LOGI(TAG, "Screen: %s", level == SCREEN_IDLE_OFF ? "off" : "bright");
    bsp_lvgl_unlock();
}

static bool thought_peer(bool remove)
{
    struct ble_gap_conn_desc conn;
    if (ble_gap_conn_find(atomic_load(&connection), &conn) != 0) return false;
    nvs_handle_t nvs;
    if (nvs_open("thought_peer", NVS_READWRITE, &nvs) != ESP_OK) return false;
    ble_addr_t previous;
    size_t size = sizeof(previous);
    esp_err_t err = nvs_get_blob(nvs, "peer", &previous, &size);
    const bool same = err == ESP_OK && size == sizeof(previous) &&
                      previous.type == conn.peer_id_addr.type &&
                      memcmp(previous.val, conn.peer_id_addr.val, sizeof(previous.val)) == 0;
    bool allowed = same;
    if (remove && same) allowed = nvs_erase_key(nvs, "peer") == ESP_OK && nvs_commit(nvs) == ESP_OK;
    if (!remove && err == ESP_ERR_NVS_NOT_FOUND)
        allowed = nvs_set_blob(nvs, "peer", &conn.peer_id_addr, sizeof(conn.peer_id_addr)) == ESP_OK &&
                  nvs_commit(nvs) == ESP_OK;
    nvs_close(nvs);
    return allowed;
}

static bool ble_linked(void)
{
    return atomic_load(&connection) != BLE_NONE &&
           atomic_load(&subscribed) && atomic_load(&authenticated);
}

static bool linked(void)
{
    if (thought_storage) return thought_phone && ble_linked();
    return cloud_route ? voice_network_status().state == VOICE_NET_CLOUD : ble_linked();
}

// Paint into LVGL's current partial RGB565 buffer. This keeps the page packed
// in memory and avoids the indexed-image decoder and its per-area bit offsets.
static void paint_page(lv_event_t *event)
{
    if (!page_visible || native_text_page) return;
    lv_display_t *display = lv_event_get_target(event);
    const lv_area_t *flush = lv_event_get_param(event);
    lv_draw_buf_t *buffer = lv_display_get_buf_active(display);
    if (!flush || !buffer || !buffer->data ||
        lv_display_get_color_format(display) != LV_COLOR_FORMAT_RGB565 ||
        buffer->header.stride < lv_area_get_width(flush) * sizeof(uint16_t)) return;

    const int origin_x = research_landscape ? WIDE_X : PAGE_X;
    const int origin_y = research_landscape ? WIDE_Y : research_view ? THOUGHT_PAGE_Y : PAGE_Y;
    const int width = research_landscape ? WIDE_W : PAGE_W;
    const int height = research_landscape ? WIDE_H : PAGE_H;
    const lv_area_t region = {
        .x1 = LV_MAX(origin_x, flush->x1), .y1 = LV_MAX(origin_y, flush->y1),
        .x2 = LV_MIN(origin_x + width - 1, flush->x2), .y2 = LV_MIN(origin_y + height - 1, flush->y2),
    };
    if (region.x1 > region.x2 || region.y1 > region.y2) return;
    for (int y = region.y1; y <= region.y2; y++) {
        uint16_t *target = (uint16_t *)(buffer->data + (y - flush->y1) * buffer->header.stride);
        const uint8_t *source = page_data[active_image] + (y - origin_y) * (width / (page_gray ? 4 : 8));
        int left = region.x1, right = region.x2;
        if (research_landscape && (y < BSP_LVGL_SCREEN_RADIUS || y >= BSP_LCD_H - BSP_LVGL_SCREEN_RADIUS)) {
            left = LV_MAX(left, BSP_LVGL_SCREEN_RADIUS);
            right = LV_MIN(right, BSP_LCD_W - BSP_LVGL_SCREEN_RADIUS - 1);
        }
        if (right >= left) {
            if (page_gray) voice_blit_gray_row(target + left - flush->x1, source, left - origin_x, right - left + 1);
            else voice_blit_mono_row(target + left - flush->x1, source, left - origin_x, right - left + 1);
        }
        const int marker_step = research_view == PAGE_THOUGHT_LIBRARY ? THOUGHT_LIST_STEP : FOLLOW_STEP;
        const int marker_y = y - origin_y - FOLLOW_TOP - selected * marker_step;
        if (((follow_view && local_pick) || (research_view == PAGE_THOUGHT_LIBRARY && research_rows)) &&
            marker_y >= 5 && marker_y <= 15) {
            const int distance = marker_y > 10 ? marker_y - 10 : 10 - marker_y;
            for (int x = LV_MAX(PAGE_X + 4, region.x1);
                 x <= LV_MIN(PAGE_X + 11 - distance, region.x2); ++x) target[x - flush->x1] = 0;
        }
        const int checklist_y = y - origin_y -
            checklist_marker_top(checklist_header, checklist_marker, checklist_step);
        if (checklist_marker >= 0 && checklist_y >= 0 && checklist_y < 16) {
            for (int x = LV_MAX(origin_x + 6, region.x1); x <= LV_MIN(origin_x + 8, region.x2); x++)
                target[x - flush->x1] = 0x315f;
        }
    }
}

static void update_battery_icon(void)
{
    if (thought_storage && !research_landscape && (battery_percent >= 0 || battery_powered))
        lv_obj_remove_flag(battery_icon, LV_OBJ_FLAG_HIDDEN);
    else lv_obj_add_flag(battery_icon, LV_OBJ_FLAG_HIDDEN);
}

static void draw(void)
{
    if (!bsp_lvgl_lock(300)) return;
    const unsigned code = atomic_load(&passkey);
    char info[72];
    if (code) snprintf(info, sizeof(info), "Pairing code: %06u", code);
    else if (ringing) snprintf(info, sizeof(info), "Reminder - press any key");
    else snprintf(info, sizeof(info), "%s", status);
    lv_label_set_text(status_label, info);
    const bool research_ui = research_phone || !linked();
    lv_obj_set_y(status_label, thought_storage ? 25 : research_ui ? 14 : 40);
    checklist_marker = checklist_mode && !checklist_menu ? checklist_selected : -1;
    page_visible = total != 0 && !thought_menu && !checklist_menu && (!research_landscape || (!recording && !waiting));
    if (page_visible && native_text_page && checklist_header)
        lv_obj_remove_flag(offline_title, LV_OBJ_FLAG_HIDDEN);
    else lv_obj_add_flag(offline_title, LV_OBJ_FLAG_HIDDEN);
    if (page_visible && native_text_page) {
        lv_obj_add_flag(picture, LV_OBJ_FLAG_HIDDEN);
        lv_obj_remove_flag(offline_viewport, LV_OBJ_FLAG_HIDDEN);
        lv_obj_add_flag(message, LV_OBJ_FLAG_HIDDEN);
    } else if (page_visible) {
        lv_obj_add_flag(offline_viewport, LV_OBJ_FLAG_HIDDEN);
        lv_obj_set_pos(picture, research_landscape ? WIDE_X : PAGE_X,
                       research_landscape ? WIDE_Y : research_view ? THOUGHT_PAGE_Y : PAGE_Y);
        lv_obj_set_size(picture, research_landscape ? WIDE_W : PAGE_W, research_landscape ? WIDE_H : PAGE_H);
        lv_obj_remove_flag(picture, LV_OBJ_FLAG_HIDDEN);
        lv_obj_add_flag(message, LV_OBJ_FLAG_HIDDEN);
        lv_obj_invalidate(picture);
    } else {
        lv_obj_add_flag(picture, LV_OBJ_FLAG_HIDDEN);
        lv_obj_add_flag(offline_viewport, LV_OBJ_FLAG_HIDDEN);
        if (!research_ui) lv_obj_remove_flag(message, LV_OBJ_FLAG_HIDDEN);
    }
    if (native_text_page) {
        for (unsigned i = 0; i < offline_row_count; i++) {
            const bool active = checklist_mode && !checklist_menu &&
                checklist_same_item(i, checklist_selected, checklist_continued_items);
            lv_obj_set_style_bg_color(offline_rows[i], lv_color_hex(0xdce8df), 0);
            lv_obj_set_style_bg_opa(offline_rows[i], active ? LV_OPA_COVER : LV_OPA_TRANSP, 0);
        }
        if (page_visible && checklist_mode && checklist_selected < offline_row_count) {
            lv_obj_update_layout(offline_viewport);
            lv_obj_t *row = offline_rows[checklist_selected];
            const int viewport = lv_obj_get_height(offline_viewport);
            const int current = lv_obj_get_y(offline_content);
            const int top = lv_obj_get_y(row), bottom = top + lv_obj_get_height(row);
            int desired = current;
            if (top + current < 0) desired = -top;
            else if (bottom + current > viewport) desired = viewport - bottom;
            lv_obj_set_y(offline_content, native_text_scroll_offset(
                desired, 0, lv_obj_get_height(offline_content), viewport));
        }
    }
    if (research_ui) {
        lv_obj_add_flag(heading, LV_OBJ_FLAG_HIDDEN);
        lv_obj_add_flag(battery, LV_OBJ_FLAG_HIDDEN);
        lv_obj_add_flag(footer, LV_OBJ_FLAG_HIDDEN);
        lv_obj_add_flag(message, LV_OBJ_FLAG_HIDDEN);
        if (page_visible && !recording && !waiting && !code && !offline_notice_until && !ringing)
            lv_obj_add_flag(status_label, LV_OBJ_FLAG_HIDDEN);
        else lv_obj_remove_flag(status_label, LV_OBJ_FLAG_HIDDEN);
    } else {
        lv_obj_remove_flag(heading, LV_OBJ_FLAG_HIDDEN);
        lv_obj_remove_flag(battery, LV_OBJ_FLAG_HIDDEN);
        lv_obj_remove_flag(footer, LV_OBJ_FLAG_HIDDEN);
        lv_obj_remove_flag(status_label, LV_OBJ_FLAG_HIDDEN);
    }
    if (thought_storage && !research_landscape) {
        lv_obj_remove_flag(clock_label, LV_OBJ_FLAG_HIDDEN);
        lv_obj_set_style_bg_color(phone_indicator, lv_color_hex(linked() ? 0x16a34a : 0xdc2626), 0);
        lv_obj_remove_flag(phone_indicator, LV_OBJ_FLAG_HIDDEN);
    } else {
        lv_obj_add_flag(clock_label, LV_OBJ_FLAG_HIDDEN);
        lv_obj_add_flag(phone_indicator, LV_OBJ_FLAG_HIDDEN);
    }
    update_battery_icon();
    lv_obj_set_style_bg_color(screen, research_ui ? lv_color_white() : lv_color_hex(0xfaf8f2), 0);
    if (checklist_menu || thought_menu) {
        const unsigned choice = checklist_menu ? checklist_action : thought_choice;
        lv_obj_set_style_text_font(message, &passport_menu_20, 0);
        lv_obj_set_style_text_line_space(message, 6, 0);
        if (thought_menu && confirm_delete) {
            lv_label_set_text_fmt(message, "删除这条闪念？\n%s 取消\n%s 删除",
                                  choice == 0 ? ">" : " ", choice == 1 ? ">" : " ");
        } else {
            const char *primary = checklist_menu ?
                ((checklist_done_items & (1u << checklist_selected)) ? "撤销完成" : "完成") :
                (research_rows == 2 ? "取消置顶" : "置顶");
            lv_label_set_text_fmt(message, "%s 返回\n%s %s\n%s 删除",
                                  choice == 0 ? ">" : " ", choice == 1 ? ">" : " ", primary,
                                  choice == 2 ? ">" : " ");
        }
        lv_obj_remove_flag(message, LV_OBJ_FLAG_HIDDEN);
        lv_obj_add_flag(status_label, LV_OBJ_FLAG_HIDDEN);
    } else {
        lv_obj_set_style_text_font(message, LV_FONT_DEFAULT, 0);
        lv_obj_set_style_text_line_space(message, 0, 0);
        lv_label_set_text(message, "Hold OK, speak after Recording appears, then release.");
    }
    const bool thought_deck = thought_storage && research_view == PAGE_THOUGHT_DECK && total;
    if (thought_deck) {
        lv_obj_remove_flag(footer, LV_OBJ_FLAG_HIDDEN);
        lv_label_set_text_fmt(footer, "%u / %u", page_index + 1, total);
    } else if (follow_view) lv_label_set_text(footer, "UP/DOWN  Pick   OK  Ask");
    else if (total) lv_label_set_text_fmt(footer, "%u/%u   Hold OK to ask", page_index + 1, total);
    else lv_label_set_text(footer, "Hold OK to ask");
    bsp_lvgl_unlock();
}

static lv_obj_t *label_at(int x, int y, int width, lv_color_t color)
{
    lv_obj_t *label = lv_label_create(screen);
    lv_obj_set_pos(label, x, y);
    lv_obj_set_width(label, width);
    lv_obj_set_style_text_color(label, color, 0);
    return label;
}

static void create_battery_icon(void)
{
    const lv_color_t ink = lv_color_hex(0x315f53);
    battery_icon = lv_obj_create(screen);
    lv_obj_remove_style_all(battery_icon);
    lv_obj_remove_flag(battery_icon, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_size(battery_icon, 30, 9);
    lv_obj_align_to(battery_icon, clock_label, LV_ALIGN_OUT_LEFT_MID, 36, 0);
    lv_obj_add_flag(battery_icon, LV_OBJ_FLAG_HIDDEN);

    lv_obj_t *outline = lv_obj_create(battery_icon);
    lv_obj_remove_style_all(outline);
    lv_obj_remove_flag(outline, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_size(outline, 18, 9);
    lv_obj_set_style_radius(outline, 2, 0);
    lv_obj_set_style_border_color(outline, ink, 0);
    lv_obj_set_style_border_width(outline, 1, 0);
    battery_level = lv_obj_create(battery_icon);
    lv_obj_remove_style_all(battery_level);
    lv_obj_remove_flag(battery_level, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_pos(battery_level, 2, 2);
    lv_obj_set_size(battery_level, 1, 5);
    lv_obj_set_style_bg_color(battery_level, ink, 0);
    lv_obj_set_style_bg_opa(battery_level, LV_OPA_COVER, 0);

    lv_obj_t *terminal = lv_obj_create(battery_icon);
    lv_obj_remove_style_all(terminal);
    lv_obj_remove_flag(terminal, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_size(terminal, 2, 3);
    lv_obj_set_pos(terminal, 18, 3);
    lv_obj_set_style_bg_color(terminal, ink, 0);
    lv_obj_set_style_bg_opa(terminal, LV_OPA_COVER, 0);

    static const lv_point_precise_t bolt[] = {{4, 0}, {1, 4}, {5, 4}, {2, 8}};
    battery_bolt = lv_line_create(battery_icon);
    lv_obj_remove_style_all(battery_bolt);
    lv_obj_set_pos(battery_bolt, 23, 0);
    lv_obj_set_size(battery_bolt, 7, 9);
    lv_line_set_points(battery_bolt, bolt, sizeof(bolt) / sizeof(bolt[0]));
    lv_obj_set_style_line_width(battery_bolt, 1, 0);
    lv_obj_set_style_line_color(battery_bolt, lv_color_hex(0xb26708), 0);
    lv_obj_add_flag(battery_bolt, LV_OBJ_FLAG_HIDDEN);
}

static bool create_screen(lv_display_t *display)
{
    if (!bsp_lvgl_lock(500)) return false;
    screen = lv_obj_create(NULL);
    lv_obj_remove_flag(screen, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_style_pad_all(screen, 0, 0);
    lv_obj_set_style_bg_color(screen, lv_color_hex(0xfaf8f2), 0);
    heading = label_at(16, 14, 175, lv_color_hex(0x172b27));
    lv_label_set_text(heading, "Pocket Q&A");
    lv_obj_set_style_text_font(heading, &lv_font_montserrat_20, 0);
    battery = label_at(191, 18, 38, lv_color_hex(0x315f53));
    clock_label = label_at(16, 7, 208, lv_color_hex(0x315f53));
    lv_obj_set_style_text_align(clock_label, LV_TEXT_ALIGN_CENTER, 0);
    lv_label_set_text(clock_label, "---- -- --  --:--");
    create_battery_icon();
    phone_indicator = lv_obj_create(screen);
    lv_obj_remove_style_all(phone_indicator);
    lv_obj_remove_flag(phone_indicator, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_size(phone_indicator, 8, 8);
    lv_obj_align_to(phone_indicator, clock_label, LV_ALIGN_OUT_RIGHT_MID, -10, 0);
    lv_obj_set_style_radius(phone_indicator, LV_RADIUS_CIRCLE, 0);
    lv_obj_set_style_bg_opa(phone_indicator, LV_OPA_COVER, 0);
    lv_obj_add_flag(phone_indicator, LV_OBJ_FLAG_HIDDEN);
    status_label = label_at(16, 40, 208, lv_color_hex(0x315f53));
    message = label_at(20, 102, 200, lv_color_hex(0x172b27));
    lv_label_set_text(message, "Hold OK, speak after Recording appears, then release.");
    picture = lv_obj_create(screen);
    lv_obj_remove_style_all(picture);
    lv_obj_remove_flag(picture, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_size(picture, PAGE_W, PAGE_H);
    lv_obj_set_pos(picture, PAGE_X, PAGE_Y);
    lv_obj_add_flag(picture, LV_OBJ_FLAG_HIDDEN);
    offline_title = lv_obj_create(screen);
    lv_obj_remove_style_all(offline_title);
    lv_obj_remove_flag(offline_title, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_pos(offline_title, PAGE_X + 8, native_text_title_y(NATIVE_PAGE_Y));
    lv_obj_set_size(offline_title, PAGE_W - 16, NATIVE_TEXT_TITLE_HEIGHT);
    lv_obj_add_flag(offline_title, LV_OBJ_FLAG_HIDDEN);
    offline_viewport = lv_obj_create(screen);
    lv_obj_remove_style_all(offline_viewport);
    lv_obj_remove_flag(offline_viewport, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_pos(offline_viewport, PAGE_X + 8, native_text_viewport_y(NATIVE_PAGE_Y, 0));
    lv_obj_set_size(offline_viewport, PAGE_W - 16, native_text_viewport_height(NATIVE_PAGE_H, 0));
    offline_content = lv_obj_create(offline_viewport);
    lv_obj_remove_style_all(offline_content);
    lv_obj_remove_flag(offline_content, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_pos(offline_content, 0, 0);
    lv_obj_set_width(offline_content, PAGE_W - 16);
    lv_obj_set_height(offline_content, LV_SIZE_CONTENT);
    lv_obj_set_flex_flow(offline_content, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_style_pad_row(offline_content, native_text_line_space(passport_text_19.line_height), 0);
    lv_obj_add_flag(offline_viewport, LV_OBJ_FLAG_HIDDEN);
    const lv_font_t *clock_font = lv_obj_get_style_text_font(clock_label, LV_PART_MAIN);
    footer = label_at(16, BSP_LCD_H - clock_font->line_height - 1, 208, lv_color_hex(0x315f53));
    lv_obj_set_style_text_align(footer, LV_TEXT_ALIGN_CENTER, 0);
    const uint32_t event_count = lv_display_get_event_count(display);
    lv_display_add_event_cb(display, paint_page, LV_EVENT_FLUSH_START, NULL);
    lv_display_add_event_cb(display, wake_frame_rendered, LV_EVENT_REFR_READY, NULL);
    if (!lv_display_get_refr_timer(display) || lv_display_get_event_count(display) != event_count + 2) {
        bsp_lvgl_unlock();
        return false;
    }
    lv_screen_load(screen);
    bsp_lvgl_unlock();
    draw();
    return true;
}

static int gatt_write(uint16_t handle, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    (void)attr;
    (void)arg;
    if (handle != atomic_load(&connection) || !ble_linked()) return BLE_ATT_ERR_INSUFFICIENT_AUTHEN;
    packet_t pkt = {.ble = true};
    const uint16_t len = OS_MBUF_PKTLEN(ctxt->om);
    if (len < 3 || len > WIRE_MAX) return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
    pkt.len = len;
    if (os_mbuf_copydata(ctxt->om, 0, len, pkt.data) != 0 ||
        xQueueSend(packets, &pkt, 0) != pdTRUE) return BLE_ATT_ERR_INSUFFICIENT_RES;
    xTaskNotifyGive(app_task);
    return 0;
}

static bool cloud_receive(const uint8_t *data, size_t len)
{
    if (len < 3 || len > WIRE_MAX) return false;
    packet_t pkt = {.len = len};
    memcpy(pkt.data, data, len);
    // Space normally opens within one application loop. Blocking here provides
    // backpressure to the server while a full answer is arriving.
    if (xQueueSend(packets, &pkt, pdMS_TO_TICKS(500)) != pdTRUE) return false;
    xTaskNotifyGive(app_task);
    return true;
}

static int notify_access(uint16_t handle, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    (void)handle;
    (void)attr;
    (void)ctxt;
    (void)arg;
    return BLE_ATT_ERR_READ_NOT_PERMITTED;
}

static const struct ble_gatt_svc_def services[] = {
    {.type = BLE_GATT_SVC_TYPE_PRIMARY, .uuid = &service_uuid.u,
     .characteristics = (struct ble_gatt_chr_def[]){
        {.uuid = &rx_uuid.u, .access_cb = gatt_write,
         .flags = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_AUTHEN},
        {.uuid = &tx_uuid.u, .val_handle = &tx_handle, .access_cb = notify_access,
         .flags = BLE_GATT_CHR_F_NOTIFY},
        {0}}},
    {0}
};

static int gap_event(struct ble_gap_event *event, void *arg);
static atomic_bool advertising_fast;
static atomic_int connection_params_mode = -1;
static TickType_t advertising_fast_until;

static void advertise(void)
{
    if (atomic_load(&ble_stopping)) return;
    const struct ble_hs_adv_fields flags = {
        .flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP,
        .uuids128 = &service_uuid, .num_uuids128 = 1, .uuids128_is_complete = 1,
    };
    const struct ble_hs_adv_fields scan = {
        .name = (const uint8_t *)NAME, .name_len = strlen(NAME), .name_is_complete = 1,
    };
    const bool fast = power_advertising_fast(xTaskGetTickCount(), advertising_fast_until);
    const power_advertising_interval_t interval = power_advertising_interval(fast);
    const struct ble_gap_adv_params params = {
        .conn_mode = BLE_GAP_CONN_MODE_UND, .disc_mode = BLE_GAP_DISC_MODE_GEN,
        .itvl_min = interval.min, .itvl_max = interval.max,
    };
    int rc = ble_gap_adv_set_fields(&flags);
    if (!rc) rc = ble_gap_adv_rsp_set_fields(&scan);
    if (!rc) rc = ble_gap_adv_start(addr_type, NULL, BLE_HS_FOREVER, &params, gap_event, NULL);
    if (rc) ESP_LOGE(TAG, "Advertising failed: %d", rc);
    else {
        atomic_store(&advertising_fast, fast);
        ESP_LOGI(TAG, "Advertising: %s", fast ? "fast discovery" : "idle");
    }
}

static void restart_advertising(void)
{
    if (ble_gap_adv_active()) {
        if (ble_gap_adv_stop() == 0) return; // ADV_COMPLETE starts the new mode.
    }
    advertise();
}

static void advertising_activity(void)
{
    advertising_fast_until = xTaskGetTickCount() + pdMS_TO_TICKS(POWER_FAST_ADVERTISING_MS);
    if (atomic_load(&connection) == BLE_NONE && !atomic_load(&ble_stopping) &&
        !atomic_load(&advertising_fast)) restart_advertising();
}

static void update_advertising(TickType_t now)
{
    if (atomic_load(&connection) != BLE_NONE || atomic_load(&ble_stopping)) return;
    const bool fast = power_advertising_fast(now, advertising_fast_until);
    if (fast != atomic_load(&advertising_fast)) restart_advertising();
}

static void update_connection_params(TickType_t now, TickType_t last_activity, bool active)
{
    const uint16_t handle = atomic_load(&connection);
    if (handle == BLE_NONE) return;
    const bool fast = power_connection_fast(now, last_activity,
        pdMS_TO_TICKS(POWER_CONNECTION_IDLE_AFTER_MS), active);
    const int mode = fast ? 1 : 0;
    if (atomic_load(&connection_params_mode) == mode) return;
    const power_connection_params_t policy = power_connection_params(fast);
    const struct ble_gap_upd_params params = {
        .itvl_min = policy.min, .itvl_max = policy.max,
        .latency = policy.latency, .supervision_timeout = policy.timeout,
        .min_ce_len = 0, .max_ce_len = 0,
    };
    const int rc = ble_gap_update_params(handle, &params);
    if (rc != 0 && rc != BLE_HS_EALREADY) ESP_LOGW(TAG, "Connection parameter request failed: %d", rc);
    else ESP_LOGI(TAG, "Connection parameters: %s", fast ? "active" : "idle");
    // Retry on the next activity-state transition rather than every main-loop tick.
    atomic_store(&connection_params_mode, mode);
}

static void clear_link(void)
{
    atomic_store(&connection, BLE_NONE);
    atomic_store(&subscribed, false);
    atomic_store(&authenticated, false);
    atomic_store(&passkey, 0);
    atomic_store(&connection_params_mode, -1);
    atomic_fetch_add(&link_epoch, 1);
    xTaskNotifyGive(app_task);
}

static int gap_event(struct ble_gap_event *event, void *arg)
{
    (void)arg;
    switch (event->type) {
    case BLE_GAP_EVENT_CONNECT:
        if (event->connect.status) {
            advertising_fast_until = xTaskGetTickCount() + pdMS_TO_TICKS(POWER_FAST_ADVERTISING_MS);
            advertise();
        } else {
            atomic_store(&connection, event->connect.conn_handle);
            atomic_store(&connection_params_mode, -1);
            ble_gap_security_initiate(event->connect.conn_handle);
        }
        break;
    case BLE_GAP_EVENT_DISCONNECT:
        clear_link();
        advertising_fast_until = xTaskGetTickCount() + pdMS_TO_TICKS(POWER_FAST_ADVERTISING_MS);
        advertise();
        break;
    case BLE_GAP_EVENT_ADV_COMPLETE:
        if (atomic_load(&connection) == BLE_NONE) advertise();
        break;
    case BLE_GAP_EVENT_SUBSCRIBE:
        if (event->subscribe.attr_handle == tx_handle &&
            event->subscribe.conn_handle == atomic_load(&connection))
            atomic_store(&subscribed, event->subscribe.cur_notify != 0);
        xTaskNotifyGive(app_task);
        break;
    case BLE_GAP_EVENT_ENC_CHANGE: {
        struct ble_gap_conn_desc desc;
        if (event->enc_change.status == 0 &&
            ble_gap_conn_find(event->enc_change.conn_handle, &desc) == 0)
            atomic_store(&authenticated, desc.sec_state.encrypted && desc.sec_state.authenticated);
        atomic_store(&passkey, 0);
        if (!atomic_load(&authenticated))
            ble_gap_terminate(event->enc_change.conn_handle, BLE_ERR_REM_USER_CONN_TERM);
        xTaskNotifyGive(app_task);
        break;
    }
    case BLE_GAP_EVENT_PASSKEY_ACTION:
        if (event->passkey.params.action == BLE_SM_IOACT_DISP) {
            const unsigned code = 100000 + esp_random() % 900000;
            struct ble_sm_io io = {.action = BLE_SM_IOACT_DISP, .passkey = code};
            atomic_store(&passkey, code);
            xTaskNotifyGive(app_task);
            return ble_sm_inject_io(event->passkey.conn_handle, &io);
        }
        return BLE_HS_ENOTSUP;
    }
    return 0;
}

static void ble_reset(int reason)
{
    clear_link();
    ESP_LOGW(TAG, "Bluetooth reset: %d", reason);
}

static void ble_sync(void)
{
    advertising_fast_until = xTaskGetTickCount() + pdMS_TO_TICKS(POWER_FAST_ADVERTISING_MS);
    if (ble_hs_util_ensure_addr(0) == 0 && ble_hs_id_infer_auto(0, &addr_type) == 0)
        advertise();
}

void ble_store_config_init(void);

static void ble_task(void *unused)
{
    (void)unused;
    nimble_port_run();
    vTaskDelete(NULL);
}

static bool setup_ble(void)
{
    if (nvs_flash_init() != ESP_OK || nimble_port_init() != ESP_OK) return false;
    ble_svc_gap_init();
    ble_svc_gatt_init();
    if (ble_svc_gap_device_name_set(NAME) || ble_gatts_count_cfg(services) ||
        ble_gatts_add_svcs(services)) return false;
    ble_hs_cfg.reset_cb = ble_reset;
    ble_hs_cfg.sync_cb = ble_sync;
    ble_hs_cfg.store_status_cb = ble_store_util_status_rr;
    ble_hs_cfg.sm_io_cap = BLE_SM_IO_CAP_DISP_ONLY;
    ble_hs_cfg.sm_bonding = 1;
    ble_hs_cfg.sm_mitm = 1;
    ble_hs_cfg.sm_sc = 1;
    ble_hs_cfg.sm_sc_only = 1;
    ble_hs_cfg.sm_sec_lvl = 4;
    ble_hs_cfg.sm_our_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
    ble_hs_cfg.sm_their_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
    ble_store_config_init();
    return xTaskCreate(ble_task, "voice_ble", NIMBLE_HS_STACK_SIZE, NULL, 9, NULL) == pdPASS;
}

static bool ble_send(const uint8_t *wire, size_t len)
{
    unsigned epoch = atomic_load(&link_epoch);
    for (int attempt = 0; attempt < 8 && ble_linked() && epoch == atomic_load(&link_epoch); attempt++) {
        uint16_t handle = atomic_load(&connection);
        if (ble_att_mtu(handle) < len + 3) return false;
        struct os_mbuf *buf = ble_hs_mbuf_from_flat(wire, len);
        if (buf && ble_gatts_notify_custom(handle, tx_handle, buf) == 0) return true;
        vTaskDelay(pdMS_TO_TICKS(3));
    }
    return false;
}

static bool send_packet_id(uint8_t type, uint16_t id, const uint8_t *data, size_t len)
{
    if (len > WIRE_MAX - 3) return false;
    uint8_t wire[WIRE_MAX] = {type, id & 255, id >> 8};
    if (len) memcpy(wire + 3, data, len);
    return cloud_route ? voice_network_send(wire, len + 3) : ble_send(wire, len + 3);
}

static bool send_packet(uint8_t type, const uint8_t *data, size_t len)
{
    return send_packet_id(type, request_id, data, len);
}

static bool offline_load(void)
{
    thought_offline_reset();
    nvs_handle_t nvs;
    esp_err_t result = nvs_open("thought_ops", NVS_READONLY, &nvs);
    if (result == ESP_ERR_NVS_NOT_FOUND) return true;
    if (result != ESP_OK) return false;
    uint8_t data[THOUGHT_OFFLINE_BLOB_MAX];
    size_t size = sizeof(data);
    result = nvs_get_blob(nvs, "queue", data, &size);
    nvs_close(nvs);
    if (result == ESP_ERR_NVS_NOT_FOUND) return true;
    return result == ESP_OK && thought_offline_decode(data, size);
}

static bool offline_save(void)
{
    uint8_t data[THOUGHT_OFFLINE_BLOB_MAX];
    const size_t size = thought_offline_encode(data, sizeof(data));
    nvs_handle_t nvs;
    const bool saved = size && nvs_open("thought_ops", NVS_READWRITE, &nvs) == ESP_OK;
    if (!saved) return false;
    const bool committed = nvs_set_blob(nvs, "queue", data, size) == ESP_OK && nvs_commit(nvs) == ESP_OK;
    nvs_close(nvs);
    return committed;
}

static bool offline_store_append(unsigned note, unsigned item, unsigned action, const uint8_t digest[8])
{
    uint8_t before[THOUGHT_OFFLINE_BLOB_MAX];
    const size_t size = thought_offline_encode(before, sizeof(before));
    if (!thought_offline_append(note, item, action, digest)) return false;
    if (offline_save()) return true;
    thought_offline_decode(before, size);
    return false;
}

static bool offline_store_acknowledge(uint32_t id)
{
    uint8_t before[THOUGHT_OFFLINE_BLOB_MAX];
    const size_t size = thought_offline_encode(before, sizeof(before));
    if (!thought_offline_acknowledge(id)) return false;
    if (offline_save()) return true;
    thought_offline_decode(before, size);
    return false;
}

static void sync_offline_operations(TickType_t now)
{
    if (!offline_loaded || !linked() || !thought_phone || !backup_available || recording ||
        sync_slot >= 0 || backup_receiving || !thought_offline_count() ||
        (offline_sending && (int32_t)(now - offline_retry_at) < 0)) return;
    thought_offline_op_t op;
    if (!thought_offline_peek(&op)) return;
    uint8_t data[THOUGHT_OFFLINE_WIRE_BYTES];
    for (unsigned i = 0; i < 4; i++) data[i] = op.id >> (8 * i);
    data[4] = op.note;
    data[5] = op.item;
    data[6] = op.operation;
    memcpy(data + 7, op.digest, 8);
    offline_operation = op.id;
    offline_sending = true;
    offline_retry_at = now + pdMS_TO_TICKS(2000);
    send_packet_id('m', ++offline_request, data, sizeof(data));
}

static void update_battery(TickType_t now, bool gauge, bool host)
{
    static RTC_DATA_ATTR thought_battery_t estimate;
    static RTC_DATA_ATTR time_t sampled_at;
    static TickType_t reported_at, logged_at;
    const int raw_soc = gauge ? bsp_battery_soc_q8() : -1;
    const int mv = gauge ? bsp_battery_mv() : -1;
    const bool source_changed = host != estimate.host;
    const time_t sample_time = time(NULL);
    const bool gap = estimate.ready && (sample_time < sampled_at || sample_time - sampled_at > 180);
    sampled_at = sample_time;
    const int soc = thought_battery_update(&estimate, raw_soc, mv, host, gap);
    const bool powered = host || estimate.charging;
    if (!logged_at || source_changed || (host && now - logged_at >= pdMS_TO_TICKS(60000))) {
        ESP_LOGI(TAG, "Battery: gauge_q8=%d cell_mv=%d shown=%d usb_host=%d trend=%d",
                 raw_soc, mv, soc, host, estimate.charging);
        logged_at = now;
    }
    if ((battery_percent != soc || battery_powered != powered) && bsp_lvgl_lock(80)) {
        battery_percent = soc;
        battery_powered = powered;
        if (soc >= 0) {
            lv_label_set_text_fmt(battery, "%d%%", soc);
            const int filled = (14 * soc + 50) / 100;
            if (filled) {
                lv_obj_set_width(battery_level, filled);
                lv_obj_remove_flag(battery_level, LV_OBJ_FLAG_HIDDEN);
            } else lv_obj_add_flag(battery_level, LV_OBJ_FLAG_HIDDEN);
        } else lv_obj_add_flag(battery_level, LV_OBJ_FLAG_HIDDEN);
        if (powered) lv_obj_remove_flag(battery_bolt, LV_OBJ_FLAG_HIDDEN);
        else lv_obj_add_flag(battery_bolt, LV_OBJ_FLAG_HIDDEN);
        update_battery_icon();
        bsp_lvgl_unlock();
    }
    if (thought_phone && linked() && raw_soc >= 0 && mv >= 0 && soc >= 0 &&
        (!reported_at || now - reported_at >= pdMS_TO_TICKS(30000))) {
        const uint32_t uptime = esp_log_timestamp() / 1000;
        const uint8_t flags = (host ? 1 : 0) | (estimate.charging ? 2 : 0);
        const uint8_t sample[] = {raw_soc & 255, raw_soc >> 8, mv & 255, mv >> 8, soc, flags,
            uptime & 255, (uptime >> 8) & 255, (uptime >> 16) & 255, uptime >> 24};
        if (send_packet('z', sample, sizeof(sample))) reported_at = now;
    }
}

static void clear_provisioning(void)
{
    memset(&provisioning, 0, sizeof(provisioning));
    memset(field_size, 0, sizeof(field_size));
    fields_received = 0;
}

static void wifi_report(uint16_t id, voice_network_status_t status)
{
    uint8_t wire[] = {'w', id & 255, id >> 8, status.state, status.reason, 0, 0, 0, 0};
    memcpy(wire + 5, &status.ipv4, 4);
    ble_send(wire, sizeof(wire));
    last_report = status;
}

static void wifi_control(const packet_t *pkt)
{
    uint16_t id = pkt->data[1] | (pkt->data[2] << 8);
    uint8_t operation = pkt->data[0];
    if (operation == 'W') {
        if (pkt->len < 5) return;
        unsigned field = pkt->data[3], offset = pkt->data[4];
        unsigned len = pkt->len - 5;
        char *fields[] = {provisioning.ssid, provisioning.password, provisioning.gateway, provisioning.token};
        const size_t caps[] = {sizeof(provisioning.ssid), sizeof(provisioning.password),
                               sizeof(provisioning.gateway), sizeof(provisioning.token)};
        if (provision_id != id) { clear_provisioning(); provision_id = id; }
        if (field >= 4 || offset != field_size[field] || offset + len >= caps[field] ||
            memchr(pkt->data + 5, 0, len)) {
            clear_provisioning();
            return;
        }
        memcpy(fields[field] + offset, pkt->data + 5, len);
        field_size[field] += len;
        fields_received |= 1u << field;
        return;
    }
    if (pkt->len != 3) return;
    bool ok = true;
    if (operation == 'J') {
        const bool tls = !field_size[2] || (field_size[2] > 6 &&
                         !strncmp(provisioning.gateway, "wss://", 6) && field_size[3] >= 24);
        const bool safe_token = strspn(provisioning.token,
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-_") == field_size[3];
        ok = provision_id == id && fields_received == 15 && field_size[0] && tls && safe_token &&
             voice_network_apply(&provisioning);
        clear_provisioning();
    } else if (operation == 'U') {
        clear_provisioning();
        ok = voice_network_forget();
    }
    wifi_query = id;
    wifi_query_active = ok;
    const voice_network_status_t status = !ok ? (voice_network_status_t){VOICE_NET_FAILED, 0, 255} :
        operation == 'J' ? (voice_network_status_t){VOICE_NET_JOINING, 0, 0} : voice_network_status();
    wifi_report(id, status);
}

static void next_request(void)
{
    request_id++;
    receiving = false;
}

static void clear_cache(void)
{
    memset(cache, 0, sizeof(cache));
}

static void show_status(const char *text)
{
    status = text;
    draw();
}

static void expect_response(const char *text)
{
    waiting = true;
    deadline = xTaskGetTickCount() + pdMS_TO_TICKS(REPLY_TIMEOUT_MS);
    show_status(text);
}

static void command(uint8_t type, uint8_t arg)
{
    if (type == 'H' || type == 'Q' || type == 'D' || type == 'N' || type == 'K' || type == 'G' ||
        (thought_phone && type == 'F')) clear_cache();
    next_request();
    if (send_packet(type, &arg, 1)) expect_response("Loading...");
    else show_status("Check Bluetooth and retry");
}

static bool show_backup_page(unsigned index);

static void edit_checklist(void)
{
    if (waiting || sync_slot >= 0) return;
    const uint8_t action = checklist_action == 1 && (checklist_done_items & (1u << checklist_selected)) ?
        3 : checklist_action;
    if (!linked()) {
        uint8_t digest[8], source[THOUGHT_CHECKLIST_LIMIT];
        if (!offline_loaded || !native_text_page || page_index >= thought_backup_count() ||
            !thought_backup_digest(digest)) return;
        memcpy(native_text_data, native_page_text, sizeof(native_text_data));
        const unsigned visible = thought_offline_apply(native_text_data, digest, page_index, source);
        if (checklist_selected >= visible) return;
        if (!offline_store_append(page_index, source[checklist_selected], action, digest)) {
            show_status("Offline queue full or unavailable");
            return;
        }
        checklist_mode = checklist_menu = false;
        offline_sending = false;
        show_backup_page(page_index);
        offline_notice_until = xTaskGetTickCount() + pdMS_TO_TICKS(2200);
        show_status("Saved; sync when connected");
        return;
    }
    const uint8_t operation[] = {checklist_token & 255, checklist_token >> 8, checklist_selected, action};
    next_request();
    if (send_packet('u', operation, sizeof(operation))) {
        clear_cache();
        checklist_mode = checklist_menu = false;
        expect_response("Updating checklist...");
    } else show_status("Check Bluetooth and retry");
}

static bool edit_offline_pin(void)
{
    if (linked() || waiting || sync_slot >= 0 || !offline_loaded || !native_text_page ||
        page_index >= thought_backup_count()) return false;
    uint8_t digest[8];
    if (!thought_backup_digest(digest)) return false;
    const bool pinned = thought_offline_pinned(digest, page_index, research_rows == 2);
    const unsigned operation = pinned ? THOUGHT_OFFLINE_UNPIN : THOUGHT_OFFLINE_PIN;
    if (!offline_store_append(page_index, 0, operation, digest)) {
        show_status("Offline queue full or unavailable");
        return true;
    }
    thought_menu = false;
    offline_sending = false;
    show_backup_page(page_index);
    offline_notice_until = xTaskGetTickCount() + pdMS_TO_TICKS(2200);
    show_status("Saved; sync when connected");
    return true;
}

static void start_record(void)
{
    backup_receiving = false;
    thought_backup_abort();
    const bool durable = thought_storage && (thought_phone || !linked());
    if ((!durable && !linked()) || !audio_ready) {
        show_status(linked() ? "Microphone unavailable" : "Connect with the Android app");
        return;
    }
    if (durable && !thought_store_begin()) {
        offline_notice_until = xTaskGetTickCount() + pdMS_TO_TICKS(2200);
        show_status("Recording queue full or unavailable");
        return;
    }
    if (bsp_audio_wake() != ESP_OK || bsp_audio_set_format(16000, 16, 1) != ESP_OK) {
        if (durable) thought_store_abort();
        show_status("Microphone unavailable");
        return;
    }
    next_request();
    clear_cache();
    waiting = false;
    sequence = 0;
    audio_replay_id = request_id;
    if (!durable && !send_packet('S', NULL, 0)) {
        bsp_audio_sleep();
        show_status("Check Bluetooth and retry");
        return;
    }
    audio_chunks = 0;
    file_recording = durable;
    recording = true;
    show_status("Recording... release OK");
}

static void finish_record(bool send_audio)
{
    recording = false;
    bsp_audio_sleep();
    if (file_recording) {
        file_recording = false;
        bool saved = send_audio && thought_store_finish();
        if (!saved) thought_store_abort();
        offline_notice_until = xTaskGetTickCount() + pdMS_TO_TICKS(2200);
        show_status(saved ? "Voice saved on Passport" : "Recording could not be saved");
        return;
    }
    uint8_t count[] = {sequence & 255, sequence >> 8};
    if (send_audio && send_packet('E', count, sizeof(count))) expect_response("Recognizing speech...");
    else {
        send_packet('X', NULL, 0);
        show_status("Recording interrupted");
    }
}

// G.711 mu-law at 8 kHz keeps the notification stream below 8 KiB/s.
static uint8_t mulaw(int sample)
{
    unsigned sign = sample < 0 ? 0x80 : 0;
    unsigned magnitude = sample < 0 ? -sample : sample;
    if (magnitude > 32635) magnitude = 32635;
    magnitude += 132;
    unsigned exponent = 7;
    for (unsigned mask = 0x4000; exponent && !(magnitude & mask); mask >>= 1) exponent--;
    return ~(sign | (exponent << 4) | ((magnitude >> (exponent + 3)) & 15));
}

static void record_chunk(void)
{
    if (bsp_audio_read(pcm, sizeof(pcm)) != ESP_OK) {
        finish_record(false);
        return;
    }
    if (file_recording) {
        uint8_t data[AUDIO_SAMPLES / 2];
        for (size_t i = 0; i < sizeof(data); i++) data[i] = mulaw(((int)pcm[2*i] + pcm[2*i+1]) / 2);
        if (!thought_store_append(data, sizeof(data))) finish_record(false);
        else if (++audio_chunks >= THOUGHT_AUDIO_CHUNKS) finish_record(true);
        return;
    }
    uint16_t mtu = cloud_route ? 247 : ble_att_mtu(atomic_load(&connection));
    size_t room = mtu > 8 ? mtu - 8 : 0;
    if (room < 32) {
        finish_record(false);
        show_status("Bluetooth MTU too small");
        return;
    }
    uint8_t data[2 + AUDIO_SAMPLES / 2];
    for (size_t offset = 0; offset < AUDIO_SAMPLES / 2;) {
        size_t len = AUDIO_SAMPLES / 2 - offset;
        if (len > room) len = room;
        data[0] = sequence & 255;
        data[1] = sequence >> 8;
        for (size_t i = 0; i < len; i++) {
            size_t sample = 2 * (offset + i);
            data[i+2] = mulaw(((int)pcm[sample] + pcm[sample+1]) / 2);
        }
        if (thought_phone) {
            unsigned slot = sequence % AUDIO_REPLAY_FRAMES;
            memcpy(audio_replay[slot].data, data, len + 2);
            audio_replay[slot].size = len + 2;
        }
        if (!send_packet('A', data, len + 2)) {
            finish_record(false);
            return;
        }
        sequence++;
        offset += len;
    }
    if (++audio_chunks >= (thought_phone ? THOUGHT_AUDIO_CHUNKS : AUDIO_CHUNKS)) finish_record(true);
}

static void sync_recording(TickType_t now)
{
    if (!thought_storage || !thought_phone || !ble_linked() || recording || waiting) return;
    if (sync_slot < 0) {
        if ((int32_t)(now - sync_at) < 0) return;
        sync_slot = thought_store_oldest(&sync_id, &sync_size);
        if (sync_slot < 0) return;
        next_request();
        sync_offset = 0;
        sequence = 0;
        audio_replay_id = request_id;
        uint8_t id[8];
        for (int i = 0; i < 8; i++) id[i] = sync_id >> (i * 8);
        if (!send_packet('S', id, sizeof(id))) { sync_slot = -1; sync_at = now + pdMS_TO_TICKS(1000); }
        return;
    }
    if (sync_offset == sync_size) {
        uint8_t count[] = {sequence & 255, sequence >> 8};
        if (send_packet('E', count, sizeof(count))) {
            expect_response("Syncing saved voice...");
            deadline = now + pdMS_TO_TICKS(8000);
        } else { sync_slot = -1; sync_at = now + pdMS_TO_TICKS(1000); }
        return;
    }
    const uint16_t mtu = ble_att_mtu(atomic_load(&connection));
    if (mtu < 40) { sync_slot = -1; sync_at = now + pdMS_TO_TICKS(3000); return; }
    unsigned slot = sequence % AUDIO_REPLAY_FRAMES;
    size_t len = sync_size - sync_offset;
    if (len > AUDIO_SAMPLES / 2) len = AUDIO_SAMPLES / 2;
    if (len > mtu - 8u) len = mtu - 8u;
    uint8_t *data = audio_replay[slot].data;
    data[0] = sequence & 255;
    data[1] = sequence >> 8;
    audio_replay[slot].size = len + 2;
    if (!thought_store_read(sync_slot, sync_offset, data + 2, len) || !send_packet('A', data, len + 2)) {
        sync_slot = -1;
        sync_at = now + pdMS_TO_TICKS(1000);
        return;
    }
    sequence++;
    sync_offset += len;
}

static bool show_page(unsigned slot)
{
    native_text_page = false;
    if (!bsp_lvgl_lock(300)) return false;
    const page_meta_t page = cache[slot];
    active_image = slot;
    page_gray = (page.flags & PAGE_GRAY) != 0;
    total = page.total;
    uint8_t previous_view = research_view;
    uint8_t previous_index = page_index;
    research_view = page.flags & (PAGE_THOUGHT_LIBRARY | PAGE_THOUGHT_DECK);
    research_landscape = (page.flags & PAGE_WIDE) != 0;
    research_rows = page.rows;
    if (previous_index != page.index || checklist_token != page.checklist_token) checklist_mode = checklist_menu = false;
    checklist_items = page.items;
    checklist_done_items = page.done_items;
    checklist_continued_items = page.continued_items;
    checklist_header = page.checklist_header;
    checklist_step = page.checklist_step;
    checklist_token = page.checklist_token;
    follow_view = (page.flags & PAGE_FOLLOW) != 0;
    local_pick = (page.flags & PAGE_LOCAL_PICK) != 0;
    if (research_view) {
        page_index = page.index;
        selected = research_view == PAGE_THOUGHT_LIBRARY && previous_view == research_view &&
                   previous_index > page_index && research_rows ? research_rows - 1 : 0;
    } else if (follow_view) selected = page.index;
    else {
        page_index = page.index;
        if (page_index + 1 == total) selected = 0;
    }
    show_status(research_view == PAGE_THOUGHT_LIBRARY ? "Your topics" :
                research_view == PAGE_THOUGHT_DECK ? "Thoughts" :
                follow_view ? "Suggested questions" :
                page_index + 1 == total ? "OK ask / DOWN suggestions" : "Answer");
    bsp_lvgl_unlock();
    return true;
}

static bool inflate_backup(unsigned index, size_t offset, size_t size, uint8_t *output, size_t expected)
{
    tinfl_decompressor *inflater = malloc(sizeof(*inflater));
    uint8_t *compressed = malloc(size);
    bool valid = false;
    if (inflater && compressed && thought_backup_read(index, offset, compressed, size)) {
        size_t written = expected;
        tinfl_init(inflater);
        valid = tinfl_decompress(inflater, compressed, &size, output, output, &written,
            TINFL_FLAG_PARSE_ZLIB_HEADER | TINFL_FLAG_USING_NON_WRAPPING_OUTPUT_BUF) == TINFL_STATUS_DONE &&
            written == expected;
    }
    free(compressed);
    free(inflater);
    return valid;
}

static lv_obj_t *native_text_label(lv_obj_t *parent, int width, const char *text, lv_color_t color)
{
    lv_obj_t *label = lv_label_create(parent);
    lv_obj_set_width(label, width);
    lv_obj_set_height(label, LV_SIZE_CONTENT);
    lv_label_set_long_mode(label, LV_LABEL_LONG_WRAP);
    lv_obj_set_style_text_font(label, &passport_text_19, 0);
    lv_obj_set_style_text_line_space(label, native_text_line_space(passport_text_19.line_height), 0);
    lv_obj_set_style_text_color(label, color, 0);
    lv_label_set_text(label, text);
    return label;
}

static lv_obj_t *native_rule(lv_obj_t *parent, int y, lv_color_t color)
{
    lv_obj_t *rule = lv_obj_create(parent);
    lv_obj_remove_style_all(rule);
    lv_obj_remove_flag(rule, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_pos(rule, 0, y);
    lv_obj_set_size(rule, PAGE_W - 16, 1);
    lv_obj_set_style_bg_color(rule, color, 0);
    lv_obj_set_style_bg_opa(rule, LV_OPA_COVER, 0);
    return rule;
}

static lv_obj_t *native_check_marker(lv_obj_t *row, bool continued, bool done, lv_color_t color)
{
    lv_obj_t *marker = lv_obj_create(row);
    lv_obj_remove_style_all(marker);
    lv_obj_remove_flag(marker, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_size(marker, 24, passport_text_19.line_height);
    if (continued) return marker;
    lv_obj_t *box = lv_obj_create(marker);
    lv_obj_remove_style_all(box);
    lv_obj_remove_flag(box, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_pos(box, 4, 6);
    lv_obj_set_size(box, 13, 13);
    lv_obj_set_style_border_color(box, color, 0);
    lv_obj_set_style_border_width(box, 1, 0);
    if (done) {
        static const lv_point_precise_t check[] = {{2, 6}, {5, 9}, {11, 2}};
        lv_obj_t *tick = lv_line_create(marker);
        lv_obj_remove_style_all(tick);
        lv_obj_set_pos(tick, 4, 6);
        lv_obj_set_size(tick, 13, 13);
        lv_line_set_points(tick, check, sizeof(check) / sizeof(check[0]));
        lv_obj_set_style_line_color(tick, color, 0);
        lv_obj_set_style_line_width(tick, 1, 0);
    }
    return marker;
}

// The phone supplies only UTF-8 lines and item state. Passport owns typeface,
// pagination, wrapping, markers, rules, strike-through, selection and scrolling.
static void render_native_text(char *text, bool checklist_title,
                               uint8_t *done_items, uint8_t *continued_items)
{
    lv_obj_clean(offline_title);
    lv_obj_clean(offline_content);
    offline_row_count = 0;
    *done_items = *continued_items = 0;
    lv_obj_set_y(offline_content, 0);
    lv_obj_set_pos(offline_viewport, PAGE_X + 8, native_text_viewport_y(NATIVE_PAGE_Y, checklist_title));
    lv_obj_set_size(offline_viewport, PAGE_W - 16,
                    native_text_viewport_height(NATIVE_PAGE_H, checklist_title));
    lv_obj_set_style_pad_row(offline_content,
        checklist_title ? 0 : native_text_line_space(passport_text_19.line_height), 0);
    if (!*text) {
        native_text_label(offline_content, PAGE_W - 16, "还没有闪念", lv_color_black());
        native_text_label(offline_content, PAGE_W - 16, "按住 OK 一秒开始录音，松开即可保存。", lv_color_black());
        lv_obj_update_layout(offline_viewport);
        return;
    }
    unsigned line_index = 0;
    char *line = text;
    while (line) {
        char *next = strchr(line, '\n');
        if (next) *next = 0;
        const native_text_line_kind_t kind = native_text_line_kind(line);
        if (kind == NATIVE_TEXT_PLAIN && checklist_title && line_index == 0) {
            lv_obj_t *title = native_text_label(offline_title, PAGE_W - 17, line, lv_color_black());
            lv_obj_set_pos(title, 0, 0);
            lv_obj_set_style_text_line_space(title, 0, 0);
            lv_label_set_long_mode(title, LV_LABEL_LONG_CLIP);
            lv_obj_t *weight = native_text_label(offline_title, PAGE_W - 17, line, lv_color_black());
            lv_obj_set_pos(weight, 1, 0);
            lv_obj_set_style_text_line_space(weight, 0, 0);
            lv_label_set_long_mode(weight, LV_LABEL_LONG_CLIP);
            native_rule(offline_title, NATIVE_TEXT_TITLE_HEIGHT - 1, lv_color_hex(0xc9c9c9));
        } else if (kind == NATIVE_TEXT_PLAIN) {
            native_text_label(offline_content, PAGE_W - 16, line, lv_color_black());
        } else {
            bool done = kind == NATIVE_TEXT_DONE;
            if (kind == NATIVE_TEXT_CONTINUED && offline_row_count > 0 &&
                (*done_items & (1u << (offline_row_count - 1)))) done = true;
            const lv_color_t color = done ? lv_color_hex(0x777777) : lv_color_black();
            lv_obj_t *row = lv_obj_create(offline_content);
            lv_obj_remove_style_all(row);
            lv_obj_remove_flag(row, LV_OBJ_FLAG_SCROLLABLE);
            lv_obj_set_width(row, PAGE_W - 16);
            lv_obj_set_height(row, LV_SIZE_CONTENT);
            lv_obj_set_flex_flow(row, LV_FLEX_FLOW_ROW);
            lv_obj_set_flex_align(row, LV_FLEX_ALIGN_START, LV_FLEX_ALIGN_START, LV_FLEX_ALIGN_START);
            lv_obj_set_style_pad_bottom(row, native_text_line_space(passport_text_19.line_height), 0);
            lv_obj_set_style_border_color(row, lv_color_hex(0xdedede), 0);
            lv_obj_set_style_border_width(row, 1, 0);
            lv_obj_set_style_border_side(row, LV_BORDER_SIDE_BOTTOM, 0);
            native_check_marker(row, kind == NATIVE_TEXT_CONTINUED, done, color);
            lv_obj_t *body = native_text_label(row, PAGE_W - 40, native_text_item_body(line, kind), color);
            lv_obj_set_style_text_decor(body, done ? LV_TEXT_DECOR_STRIKETHROUGH : LV_TEXT_DECOR_NONE, 0);
            if (offline_row_count < THOUGHT_CHECKLIST_LIMIT) {
                if (done) *done_items |= 1u << offline_row_count;
                if (kind == NATIVE_TEXT_CONTINUED) *continued_items |= 1u << offline_row_count;
                offline_rows[offline_row_count++] = row;
            }
        }
        line_index++;
        line = next ? next + 1 : NULL;
    }
    if (offline_row_count) lv_obj_set_style_border_width(offline_rows[offline_row_count - 1], 0, 0);
    lv_obj_update_layout(offline_viewport);
}

static bool present_native_text(page_meta_t page, unsigned slot, char *text, size_t text_size)
{
    unsigned lines = 1;
    for (size_t i = 0; i < text_size; i++) {
        if (text[i] == 0 || (text[i] == '\n' && ++lines > THOUGHT_CHECKLIST_LIMIT + 1)) return false;
    }
    memcpy(native_page_text, text, text_size + 1);
    uint8_t digest[8];
    if (offline_loaded && thought_backup_digest(digest)) {
        thought_offline_apply(text, digest, page.index, NULL);
        if (page.rows) page.rows = thought_offline_pinned(digest, page.index, page.rows == 2) ? 2 : 1;
    }
    if (!bsp_lvgl_lock(300)) return false;
    uint8_t done_items, continued_items;
    render_native_text(text, page.checklist_header, &done_items, &continued_items);
    bsp_lvgl_unlock();
    page.items = offline_row_count;
    page.done_items = done_items;
    page.continued_items = continued_items;
    page.valid = true;
    cache[slot] = page;
    if (!show_page(slot)) return false;
    // The widgets are the page. Do not let the raster cache reuse metadata without text.
    cache[slot].valid = false;
    native_text_page = true;
    draw();
    return true;
}

static bool show_backup_text(unsigned index, size_t size, const uint8_t header[THOUGHT_BACKUP_ITEM_HEADER])
{
    const size_t text_size = header[2] | (unsigned)header[3] << 8;
    if (!text_size || THOUGHT_BACKUP_ITEM_HEADER + text_size != size) return false;
    char *text = malloc(text_size + 1);
    if (!text) return false;
    if (!thought_backup_read(index, THOUGHT_BACKUP_ITEM_HEADER, text, text_size)) {
        free(text);
        return false;
    }
    text[text_size] = 0;
    const unsigned slot = (active_image + 1) % PAGE_SLOTS;
    const page_meta_t page = {.index = index, .total = thought_backup_count(),
                              .flags = PAGE_THOUGHT_DECK, .rows = header[0] & 3,
                              .items = (header[0] & 0x7f) >> 2,
                              .checklist_header = (header[0] & 0x80) != 0};
    const bool shown = present_native_text(page, slot, text, text_size);
    free(text);
    return shown;
}

static bool scroll_native_text(bool forward)
{
    if (!native_text_page || checklist_mode || !bsp_lvgl_lock(300)) return false;
    lv_obj_update_layout(offline_viewport);
    const int viewport = lv_obj_get_height(offline_viewport);
    const int content = lv_obj_get_height(offline_content);
    const int current = lv_obj_get_y(offline_content);
    const int line = passport_text_19.line_height + native_text_line_space(passport_text_19.line_height);
    const int step = viewport > line ? viewport - line : line;
    const int next = native_text_scroll_offset(current, forward ? -step : step, content, viewport);
    if (next != current) lv_obj_set_y(offline_content, next);
    bsp_lvgl_unlock();
    return next != current;
}

static bool show_backup_page(unsigned index)
{
    const size_t size = thought_backup_item_size(index);
    uint8_t header[THOUGHT_BACKUP_ITEM_HEADER];
    if (!size || !thought_backup_read(index, 0, header, sizeof(header))) return false;
    size_t offset = sizeof(header) + (header[2] | (unsigned)header[3] << 8);
    const uint8_t rows = header[0] & 3, items = (header[0] & 0x7f) >> 2, format = header[1] & 7;
    const uint8_t row_step = (header[1] >> 3) + 20;
    if (rows < 1 || rows > 2 || items > THOUGHT_CHECKLIST_LIMIT || format < 1 || format > 6 ||
        (format == 6 ? offset != size : offset >= size)) return false;
    if (format == 6) return show_backup_text(index, size, header);
    const unsigned slot = (active_image + 1) % PAGE_SLOTS;
    cache[slot].valid = false;
    if (format == 2) {
        if (size - offset != THOUGHT_BACKUP_COMPACT_BYTES ||
            !thought_backup_read(index, offset, page_data[slot], THOUGHT_BACKUP_COMPACT_BYTES)) return false;
        voice_expand_compact_gray(page_data[slot], PAGE_W, PAGE_H,
                                  THOUGHT_BACKUP_COMPACT_W, THOUGHT_BACKUP_COMPACT_H, false);
    } else if (format >= 4) {
        const size_t expected = format == 4 ? PAGE_GRAY_BYTES : THOUGHT_BACKUP_COMPACT_BYTES * 2;
        if (!inflate_backup(index, offset, size - offset, page_data[slot], expected)) return false;
        if (format == 5) voice_expand_compact_gray(page_data[slot], PAGE_W, PAGE_H,
                                THOUGHT_BACKUP_COMPACT_W, THOUGHT_BACKUP_COMPACT_H, true);
    } else {
        const size_t expected = format == 3 ? PAGE_GRAY_BYTES : PAGE_BYTES;
        voice_page_decoder_t state = {0};
        uint8_t chunk[128];
        while (offset < size) {
            const size_t count = size - offset > sizeof(chunk) ? sizeof(chunk) : size - offset;
            if (!thought_backup_read(index, offset, chunk, count) ||
                !voice_page_decode(&state, page_data[slot], expected, chunk, count)) return false;
            offset += count;
        }
        if (state.written != expected || state.pending) return false;
    }
    cache[slot] = (page_meta_t){.index = index, .total = thought_backup_count(),
                                .flags = PAGE_THOUGHT_DECK | (format == 1 ? 0 : PAGE_GRAY),
                                .rows = rows, .items = items, .valid = true,
                                .checklist_step = (header[1] >> 3) ? row_step : CHECKLIST_DEFAULT_ROW_STEP,
                                .checklist_header = (header[0] & 0x80) != 0};
    return show_page(slot);
}

static void update_clock(time_t now)
{
    if (!thought_storage || now < CLOCK_VALID_SINCE || clock_minute == now / 60 || !bsp_lvgl_lock(20)) return;
    const time_t local = now + (time_t)clock_offset * 60;
    struct tm parts;
    char label[24];
    if (gmtime_r(&local, &parts) && strftime(label, sizeof(label), "%Y-%m-%d  %H:%M", &parts)) {
        lv_label_set_text(clock_label, label);
        clock_minute = now / 60;
    }
    bsp_lvgl_unlock();
}

static void start_reminder_tone(void)
{
    esp_err_t result = audio_ready ? bsp_audio_wake() : ESP_ERR_INVALID_STATE;
    if (result == ESP_OK) result = bsp_audio_set_format(REMINDER_SAMPLE_RATE, 16, 1);
    if (result != ESP_OK) {
        ESP_LOGW(TAG, "Reminder playback failed: %s", esp_err_to_name(result));
        bsp_audio_sleep();
        show_status("Reminder");
        return;
    }
    ring_sample = 0;
    ring_volume = reminder_tone_volume(ring_sample);
    bsp_audio_set_volume(ring_volume);
    ring_started = xTaskGetTickCount();
    ringing = true;
    draw();
    ESP_LOGI(TAG, "Reminder tones started at volume %u", ring_volume);
}

static void stop_reminder_tone(const char *reason)
{
    ringing = false;
    offline_notice_until = 0;
    bsp_audio_sleep();
    draw();
    ESP_LOGI(TAG, "Reminder tones stopped: %s", reason);
}

static void play_reminder_chunk(void)
{
    if (reminder_tone_timed_out(xTaskGetTickCount(), ring_started, pdMS_TO_TICKS(REMINDER_DURATION_MS)) ||
        ring_sample >= REMINDER_SAMPLE_COUNT) {
        stop_reminder_tone("finished");
        return;
    }
    // At most one PCM block between key checks. Suspending I2S drops queued audio on dismiss.
    const uint32_t left = REMINDER_SAMPLE_COUNT - ring_sample;
    const unsigned count = left < AUDIO_SAMPLES ? left : AUDIO_SAMPLES;
    const uint8_t volume = reminder_tone_volume(ring_sample);
    if (volume != ring_volume) {
        ring_volume = volume;
        bsp_audio_set_volume(volume);
        ESP_LOGI(TAG, "Reminder volume: %u", volume);
    }
    for (unsigned i = 0; i < count; i++) pcm[i] = reminder_tone_sample(ring_sample + i);
    const esp_err_t result = bsp_audio_write(pcm, count * sizeof(pcm[0]));
    if (result == ESP_OK) ring_sample += count;
    else {
        ESP_LOGW(TAG, "Reminder playback failed: %s", esp_err_to_name(result));
        stop_reminder_tone("audio error");
    }
}

static bool check_reminders(time_t now)
{
    if (!backup_available || recording || ringing || keys_down || now < CLOCK_VALID_SINCE ||
        now / 60 <= alarm_checked / 60) return false;
    const time_t from = alarm_checked ? alarm_checked : now - 60;
    alarm_checked = now;
    const unsigned count = thought_backup_count();
    for (unsigned index = 0; index < count; index++) {
        uint32_t alarms[THOUGHT_BACKUP_ALARMS];
        if (!thought_backup_read(index, 4, alarms, sizeof(alarms))) continue;
        for (unsigned slot = 0; slot < THOUGHT_BACKUP_ALARMS; slot++) {
            const uint32_t alarm = alarms[slot];
            if (alarm && alarm > from && alarm <= now) {
                if (!linked()) show_backup_page(index);
                offline_notice_until = xTaskGetTickCount() + pdMS_TO_TICKS(5000);
                start_reminder_tone();
                return true;
            }
        }
    }
    return false;
}

static void enter_standby(void)
{
    if (usb_serial_jtag_is_connected() || bsp_button_read_mv() < BSP_BTN_MV_RELEASED_MIN ||
        uxQueueMessagesWaiting(keys) ||
        uxQueueMessagesWaiting(packets)) return;

    // Only an intentional function-key press may leave deep sleep. Due reminders
    // are picked up by check_reminders() after the next key wake instead of
    // starting the board (and potentially its display) on their own.
    esp_err_t result = esp_deep_sleep_enable_gpio_wakeup(1ULL << BSP_BTN_GPIO, ESP_GPIO_WAKEUP_GPIO_LOW);
    if (result != ESP_OK) {
        ESP_LOGW(TAG, "Standby wake setup failed: %s", esp_err_to_name(result));
        sleep_idle_since = xTaskGetTickCount();
        return;
    }

    // IDF 5.5.3 enables a timer even before the first automatic light sleep.
    // Block tickless idle from rearming it while BLE and the drivers shut down.
    // The lock stays held until deep sleep resets the CPU.
    if (lit_screen_lock && esp_pm_lock_acquire(lit_screen_lock) != ESP_OK) {
        ESP_LOGW(TAG, "Cannot suspend automatic light sleep");
        sleep_idle_since = xTaskGetTickCount();
        return;
    }
    result = esp_sleep_disable_wakeup_source(ESP_SLEEP_WAKEUP_TIMER);
    if (result != ESP_OK && result != ESP_ERR_INVALID_STATE) {
        if (lit_screen_lock) esp_pm_lock_release(lit_screen_lock);
        ESP_LOGW(TAG, "Cannot clear standby timer: %s", esp_err_to_name(result));
        sleep_idle_since = xTaskGetTickCount();
        return;
    }

    standby_state.alarm_checked = alarm_checked;
    standby_state.clock_offset = clock_offset;
    standby_state.page_index = page_index;
    wake_trace.deep_attempts++;
    standby_state.sleep_entries++;
    standby_state.shutting_down = true;
    wake_trace.stage = STOP_BLE;
    atomic_store(&ble_stopping, true);
    if (nimble_port_stop() != 0) esp_restart();
    wake_trace.stage = STOP_CONTROLLER;
    nimble_port_deinit();
    wake_trace.stage = STOP_BUTTON;

    // These BSP operations hand off pins permanently until the next boot.
    int key_level;
    if (bsp_button_prepare_deep_sleep(&key_level) != ESP_OK || key_level != 1) esp_restart();
    wake_trace.stage = STOP_AUDIO;
    // Keep the fuel gauge measuring while the CPU sleeps. USB power may be
    // connected during deep sleep, and waking a suspended gauge resets its SOC calculation.
    if (audio_ready) {
        bsp_audio_sleep();
        bsp_audio_prepare_deep_sleep();
    }
    wake_trace.stage = STOP_I2C;
    bsp_i2c_prepare_deep_sleep();
    wake_trace.stage = STOP_DISPLAY;
    if (!bsp_lvgl_lock(1000)) esp_restart();
    bsp_display_prepare_deep_sleep();
    ESP_LOGI(TAG, "Deep sleep: waiting for a function key");
    wake_trace.deep_starts++;
    wake_trace.stage = WAKE_DEEP_SLEEP;
    bsp_button_capture_next_wake();
    esp_deep_sleep_start();
}

static int cached_page(uint8_t index)
{
    for (unsigned i = 0; i < PAGE_SLOTS; i++) {
        if (!cache[i].valid || cache[i].total != total) continue;
        if (index == FOLLOW_HINT) {
            if (cache[i].flags & PAGE_LOCAL_PICK) return i;
        } else if (!(cache[i].flags & PAGE_FOLLOW) && cache[i].index == index) {
            return i;
        }
    }
    return -1;
}

static void navigate(uint8_t target, bool forward)
{
    const int slot = cached_page(target);
    if (slot < 0) {
        command(target == FOLLOW_HINT ? 'F' : 'P', target == FOLLOW_HINT ? 0 : target);
        return;
    }
    if (!show_page(slot) || target == FOLLOW_HINT) return;
    const int neighbor = forward ? (target + 1 < total ? target + 1 : research_view ? -1 : FOLLOW_HINT) : target - 1;
    if (neighbor >= 0 && cached_page(neighbor) < 0) {
        next_request();
        const uint8_t hint = neighbor;
        send_packet('L', &hint, 1);
    }
}

static void select_follow(uint8_t choice)
{
    if (!local_pick && research_view != PAGE_THOUGHT_LIBRARY) { command('F', choice); return; }
    if (!bsp_lvgl_lock(300)) return;
    uint8_t old = selected;
    selected = choice;
    const int top = PAGE_Y + FOLLOW_TOP;
    const int step = research_view == PAGE_THOUGHT_LIBRARY ? THOUGHT_LIST_STEP : FOLLOW_STEP;
    const lv_area_t old_marker = {PAGE_X + 4, top + old * step + 5,
                                  PAGE_X + 11, top + old * step + 15};
    const lv_area_t new_marker = {PAGE_X + 4, top + choice * step + 5,
                                  PAGE_X + 11, top + choice * step + 15};
    lv_obj_invalidate_area(picture, &old_marker);
    lv_obj_invalidate_area(picture, &new_marker);
    bsp_lvgl_unlock();
}

static void handle_key(key_event_t key)
{
    const uint8_t mask = 1u << key.key;
    if (ringing && key.action == BSP_BTN_PRESS) {
        wake_keys |= mask;
        stop_reminder_tone("key pressed");
        return;
    }
    if (screen_idle_wake_only(&wake_keys, mask, key.action == BSP_BTN_PRESS,
                              key.action == BSP_BTN_RELEASE, screen_level)) return;
    if (key.action == BSP_BTN_PRESS) {
        keys_down |= mask;
        keys_held &= ~mask;
        if (key.key == BSP_BTN_OK) ok_pressed_at = xTaskGetTickCount();
        return;
    }
    if (key.action == BSP_BTN_LONG) {
        if (thought_storage && key.key == BSP_BTN_UP && (keys_down & mask)) {
            // End the active press before blanking, and swallow its eventual release.
            keys_down &= ~mask;
            wake_keys |= mask;
            if (!recording && !ringing && !atomic_load(&passkey)) set_screen_level(SCREEN_IDLE_OFF);
            return;
        }
        if (thought_storage && key.key == BSP_BTN_DOWN && checklist_items && (keys_down & mask) &&
            !recording && !atomic_load(&passkey)) {
            keys_held |= mask;
            checklist_mode = !checklist_mode;
            checklist_menu = false;
            checklist_selected = 0;
            thought_menu = false;
            draw();
            return;
        }
        if (thought_phone || (thought_storage && !linked())) return;
        keys_held |= mask;
        if (key.key == BSP_BTN_OK && !recording) start_record();
        else if (key.key != BSP_BTN_OK && !recording && linked() && !research_phone)
            command(key.key == BSP_BTN_UP ? 'D' : 'N', 0);
        return;
    }
    const bool tapped = (keys_down & mask) && !(keys_held & mask);
    keys_down &= ~mask;
    keys_held &= ~mask;
    if (key.key == BSP_BTN_OK && recording) { finish_record(true); return; }
    if (!tapped || recording) return;
    const bsp_btn_t button = key.key;
    if (checklist_mode) {
        if (checklist_menu) {
            if (button == BSP_BTN_UP && checklist_action > 0) checklist_action--;
            if (button == BSP_BTN_DOWN && checklist_action < 2) checklist_action++;
            if (button == BSP_BTN_OK) {
                if (checklist_action == 0) checklist_menu = false;
                else edit_checklist();
            }
        } else {
            if (button == BSP_BTN_UP)
                checklist_selected = checklist_previous_item(checklist_selected, checklist_continued_items);
            if (button == BSP_BTN_DOWN)
                checklist_selected = checklist_next_item(checklist_selected, checklist_items, checklist_continued_items);
            if (button == BSP_BTN_OK) { checklist_menu = true; checklist_action = 0; }
        }
        draw();
        return;
    }
    if (thought_menu) {
        if (button == BSP_BTN_UP && thought_choice) thought_choice--;
        if (button == BSP_BTN_DOWN && thought_choice < (confirm_delete ? 1 : 2)) thought_choice++;
        if (button == BSP_BTN_OK) {
            if (!confirm_delete && thought_choice == 1 && edit_offline_pin()) {
                draw();
                return;
            }
            if (thought_choice != 0 && (!thought_phone || waiting || sync_slot >= 0)) {
                if (confirm_delete) {
                    confirm_delete = false;
                    thought_choice = 2;
                }
                draw();
                return;
            }
            if (!confirm_delete && thought_choice == 2) {
                confirm_delete = true;
                thought_choice = 0;
            } else {
                thought_menu = false;
                if (thought_choice == 1) command(confirm_delete ? 'D' : 'F', page_index);
            }
        }
        draw();
        return;
    }
    if (button == BSP_BTN_OK && total && research_view == PAGE_THOUGHT_DECK && research_rows &&
        (thought_phone || (thought_storage && !linked()))) {
        thought_menu = true;
        confirm_delete = false;
        thought_choice = 0;
        draw();
        return;
    }
    if (waiting || sync_slot >= 0) return;
    if ((button == BSP_BTN_UP || button == BSP_BTN_DOWN) && scroll_native_text(button == BSP_BTN_DOWN)) return;
    if (!linked()) {
        unsigned count = thought_backup_count();
        if (count && button == BSP_BTN_UP && page_index) show_backup_page(page_index - 1);
        else if (count && button == BSP_BTN_DOWN && page_index + 1u < count) show_backup_page(page_index + 1);
        return;
    }
    if (!total) return;
    if (research_view == PAGE_THOUGHT_LIBRARY) {
        if (button == BSP_BTN_OK && research_rows) command('K', page_index * 4 + selected);
        else if (button == BSP_BTN_UP && selected) select_follow(selected - 1);
        else if (button == BSP_BTN_UP && page_index) navigate(page_index - 1, false);
        else if (button == BSP_BTN_DOWN && selected + 1 < research_rows) select_follow(selected + 1);
        else if (button == BSP_BTN_DOWN && page_index + 1 < total) navigate(page_index + 1, true);
        return;
    }
    if (research_view == PAGE_THOUGHT_DECK) {
        if (button == BSP_BTN_OK && !thought_phone) command('G', 0);
        else if (button == BSP_BTN_UP && page_index) navigate(page_index - 1, false);
        else if (button == BSP_BTN_DOWN && page_index + 1 < total) navigate(page_index + 1, true);
        return;
    }
    if (button == BSP_BTN_OK && (follow_view || page_index + 1 == total)) command('Q', selected);
    else if (button == BSP_BTN_UP && follow_view) {
        if (selected) select_follow(selected - 1);
        else navigate(total - 1, false);
    } else if (button == BSP_BTN_DOWN && follow_view) select_follow((selected + 1) % 3);
    else if (button == BSP_BTN_UP && page_index > 0) navigate(page_index - 1, false);
    else if (button == BSP_BTN_DOWN) navigate(page_index + 1 < total ? page_index + 1 : FOLLOW_HINT, true);
}

static unsigned staging_slot(uint8_t index, uint8_t flags)
{
    unsigned slot = (active_image + 1) % PAGE_SLOTS;
    int eviction_score = -1;
    for (unsigned i = 0; i < PAGE_SLOTS; i++) {
        if (i == active_image) continue;
        if (!cache[i].valid || (cache[i].index == index && ((cache[i].flags ^ flags) & PAGE_FOLLOW) == 0)) return i;
        int logical_index = (cache[i].flags & PAGE_FOLLOW) ? total : cache[i].index;
        int distance = logical_index - (follow_view ? total : page_index);
        if (distance < 0) distance = -distance;
        if (distance > eviction_score) {
            eviction_score = distance;
            slot = i;
        }
    }
    return slot;
}

// Backup transactions use their own request ID so paging and audio can continue.
static void backup_control(const packet_t *pkt)
{
    const uint8_t *p = pkt->data;
    const uint16_t id = p[1] | (p[2] << 8);
    uint8_t reply[] = {'j', p[1], p[2], 254};
    if (p[0] == 'j' && pkt->len == 12) {
        backup_receiving = false;
        thought_backup_abort();
        if (recording || sync_slot >= 0) reply[3] = 253;
        else if (thought_offline_count()) reply[3] = 252;
        else if (thought_backup_matches(p[3], p + 4)) reply[3] = 255;
        else if (thought_backup_begin(p[3], p + 4)) {
            backup_id = id;
            backup_count = p[3];
            backup_index = 0;
            backup_receiving = backup_count != 0;
            reply[3] = backup_receiving ? 0 : thought_backup_commit() ? 255 : 254;
        }
    } else if (p[0] == 'k') {
        if (backup_receiving && id == backup_id &&
            (recording || pkt->len < 7 || p[3] != backup_index ||
             !thought_backup_append(p[4] | (p[5] << 8), p + 6, pkt->len - 6))) {
            backup_receiving = false;
            thought_backup_abort();
        }
        return;
    } else if (p[0] == 'l' && pkt->len == 6 && backup_receiving && id == backup_id) {
        if (p[3] == backup_index && thought_backup_finish_item(p[4] | (p[5] << 8))) {
            if (++backup_index < backup_count) reply[3] = backup_index;
            else {
                backup_receiving = false;
                reply[3] = thought_backup_commit() ? 255 : 254;
            }
        } else {
            backup_receiving = false;
            thought_backup_abort();
        }
    }
    ble_send(reply, sizeof(reply));
}

static void handle_rx(const packet_t *pkt)
{
    const uint8_t *p = pkt->data;
    if (pkt->ble && p[0] == 'M' && (pkt->len == 3 || (pkt->len == 4 && p[3] == 1))) {
        if (thought_storage && pkt->len == 4 && !thought_peer(false)) {
            const uint8_t busy[] = {'b', 0, 0, 0};
            ble_send(busy, sizeof(busy));
            return;
        }
        research_phone = true;
        thought_phone = pkt->len == 4;
        return;
    }
    if (pkt->ble && p[0] == 'f' && pkt->len == 3 && thought_storage && thought_phone) {
        bool removed = thought_peer(true);
        const uint8_t reply[] = {'b', p[1], p[2], removed};
        ble_send(reply, sizeof(reply));
        if (removed) { research_phone = thought_phone = false; waiting = false; sync_slot = -1; }
        return;
    }
    if (pkt->ble && thought_phone && backup_available && (p[0] == 'j' || p[0] == 'k' || p[0] == 'l')) {
        backup_control(pkt);
        return;
    }
    if (pkt->ble && thought_phone && p[0] == 'm' && pkt->len == 8 && offline_sending &&
        (p[1] | (p[2] << 8)) == offline_request && (p[7] == 1 || p[7] == 2)) {
        uint32_t id;
        memcpy(&id, p + 3, sizeof(id));
        if (id == offline_operation && offline_store_acknowledge(id)) {
            const bool conflict = p[7] == 2;
            offline_sending = false;
            offline_retry_at = xTaskGetTickCount();
            if (!thought_offline_count()) {
                command('G', 0);
                offline_notice_until = xTaskGetTickCount() + pdMS_TO_TICKS(4000);
                show_status(conflict ? "Sync conflict; check phone" : "Offline edits synced");
            }
        }
        return;
    }
    if (pkt->ble && thought_phone && p[0] == 't' && pkt->len == 9) {
        uint32_t epoch;
        int16_t offset;
        memcpy(&epoch, p + 3, sizeof(epoch));
        memcpy(&offset, p + 7, sizeof(offset));
        if (epoch >= CLOCK_VALID_SINCE && offset >= -840 && offset <= 840) {
            const struct timeval when = {.tv_sec = epoch};
            if (settimeofday(&when, NULL) == 0) {
                clock_offset = offset;
                clock_minute = -1;
            }
        }
        return;
    }
    if (pkt->ble && research_phone && p[0] == 'Y' && pkt->len == 4 && !recording && sync_slot < 0) {
        thought_menu = false;
        checklist_mode = checklist_menu = false;
        command(p[3] == 255 ? 'G' : 'K', p[3] == 255 ? 0 : p[3]);
        return;
    }
    if (pkt->ble && (p[0] == 'W' || p[0] == 'J' || p[0] == 'V' || p[0] == 'U')) {
        wifi_control(pkt);
        return;
    }
    if (pkt->ble == cloud_route) return;
    if ((p[1] | (p[2] << 8)) != request_id) return;
    size_t len = pkt->len - 3;
    p += 3;
    if (thought_phone && pkt->ble && pkt->data[0] == 'a' && len == 0 && waiting &&
        sync_slot >= 0 && sync_offset == sync_size) {
        if (thought_store_ack(sync_slot, sync_id)) {
            sync_slot = -1;
            waiting = false;
            sync_at = xTaskGetTickCount() + pdMS_TO_TICKS(200);
            show_status("Voice synced");
        }
        return;
    }
    if (sync_slot >= 0 && pkt->ble && pkt->data[0] == '!') {
        sync_slot = -1;
        waiting = false;
        sync_at = xTaskGetTickCount() + pdMS_TO_TICKS(2000);
        show_status("Voice kept on Passport");
        return;
    }
    if (thought_phone && pkt->ble && pkt->data[0] == 'r' && len == 2 && request_id == audio_replay_id) {
        const uint16_t wanted = p[0] | (p[1] << 8);
        if (wanted < sequence && sequence - wanted <= AUDIO_REPLAY_FRAMES) {
            const unsigned slot = wanted % AUDIO_REPLAY_FRAMES;
            send_packet('A', audio_replay[slot].data, audio_replay[slot].size);
        } else if (recording) finish_record(false);
        else send_packet('X', NULL, 0);
        return;
    }
    const size_t expected = incoming_native ? incoming_text_size :
                            incoming.flags & PAGE_GRAY ? PAGE_GRAY_BYTES :
                            incoming.flags & PAGE_WIDE ? WIDE_BYTES : PAGE_BYTES;
    switch (pkt->data[0]) {
    case 'N': {
        const uint16_t text_size = p[10] | (p[11] << 8);
        if (!thought_phone || len != 12 || !p[1] || p[0] >= p[1] || text_size > NATIVE_TEXT_MAX ||
            !(p[2] & PAGE_THOUGHT_DECK) ||
            (p[2] & (PAGE_THOUGHT_LIBRARY | PAGE_FOLLOW | PAGE_LOCAL_PICK | PAGE_WIDE | PAGE_GRAY | PAGE_PREFETCH)) ||
            p[3] > 2 || p[4] > THOUGHT_CHECKLIST_LIMIT ||
            ((p[2] & PAGE_CHECKLIST) != 0) != (p[4] > 0) || !waiting) return;
        incoming_native = true;
        incoming_text_size = text_size;
        incoming = (page_meta_t){.index = p[0], .total = p[1], .flags = p[2], .rows = p[3],
                                 .items = p[4], .checklist_token = p[5] | (p[6] << 8),
                                 .done_items = p[7], .continued_items = p[9],
                                 .checklist_header = p[4] > 0, .valid = true};
        incoming_slot = staging_slot(p[0], p[2]);
        cache[incoming_slot].valid = false;
        decoder = (voice_page_decoder_t){0};
        encoding = 'N';
        receiving = true;
        break;
    }
    case 'B':
        if ((len != 3 && len != 4 && len != 7 && len != 8 && len != 9 && len != 10) || !p[1] ||
            ((len >= 7) != ((p[2] & PAGE_CHECKLIST) != 0)) ||
            (len >= 7 && (!thought_phone || !(p[2] & PAGE_THOUGHT_DECK) || p[3] < 1 || p[3] > 2 ||
                          p[4] < 1 || p[4] > THOUGHT_CHECKLIST_LIMIT)) ||
            (len >= 9 && (p[8] < 20 || p[8] > 51)) ||
            ((p[2] & PAGE_GRAY) && (!thought_phone || !(p[2] & PAGE_THOUGHT_DECK) || (p[2] & PAGE_WIDE))) ||
            ((p[2] & PAGE_WIDE) && !(p[2] & PAGE_THOUGHT_DECK)) ||
            p[0] >= ((p[2] & PAGE_FOLLOW) ? 3 : p[1]) || (len == 4 && p[3] > 4)) return;
        if ((p[2] & PAGE_PREFETCH) ? (waiting || !total || p[1] != total) : !waiting) return;
        // An unsolicited neighbor must not overwrite the page currently visible.
        if ((p[2] & PAGE_PREFETCH) && cached_page((p[2] & PAGE_FOLLOW) ? FOLLOW_HINT : p[0]) >= 0) return;
        if (!(p[2] & PAGE_PREFETCH) && research_view != (p[2] & (PAGE_THOUGHT_LIBRARY | PAGE_THOUGHT_DECK))) clear_cache();
        incoming_native = false;
        incoming = (page_meta_t){.index = p[0], .total = p[1], .flags = p[2],
                                 .rows = len >= 4 ? p[3] : 0, .items = len >= 7 ? p[4] : 0,
                                 .checklist_token = len >= 7 ? p[5] | (p[6] << 8) : 0, .valid = true,
                                 .done_items = len >= 8 ? p[7] : 0, .checklist_header = len >= 8,
                                 .checklist_step = len >= 9 ? p[8] : CHECKLIST_DEFAULT_ROW_STEP,
                                 .continued_items = len == 10 ? p[9] : 0};
        incoming_slot = staging_slot(p[0], p[2]);
        cache[incoming_slot].valid = false;
        decoder = (voice_page_decoder_t){0};
        encoding = 0;
        receiving = true;
        break;
    case 'C':
        if (!receiving || encoding == 'R' || decoder.written > expected ||
            len > expected - decoder.written) { receiving = false; return; }
        if (incoming_native) {
            if (encoding != 'N') { receiving = false; return; }
            memcpy(native_text_data + decoder.written, p, len);
        } else {
            encoding = 'C';
            memcpy(page_data[incoming_slot] + decoder.written, p, len);
        }
        decoder.written += len;
        break;
    case 'R':
        if (!receiving || incoming_native || encoding == 'C') { receiving = false; return; }
        encoding = 'R';
        receiving = voice_page_decode(&decoder, page_data[incoming_slot], expected, p, len);
        break;
    case 'Z':
        if (!receiving || decoder.written != expected || decoder.pending || len != 0) return;
        receiving = false;
        if (incoming_native) {
            native_text_data[decoder.written] = 0;
            waiting = false;
            waiting = !present_native_text(incoming, incoming_slot, native_text_data, decoder.written);
            break;
        }
        cache[incoming_slot] = incoming;
        if (!(incoming.flags & PAGE_PREFETCH)) {
            waiting = false;
            waiting = !show_page(incoming_slot);
        }
        break;
    case 'I':
        if (!waiting) return;
        clear_cache();
        total = selected = 0;
        research_view = 0;
        checklist_items = 0;
        checklist_mode = checklist_menu = false;
        research_landscape = false;
        follow_view = receiving = waiting = false;
        show_status("Ready");
        break;
    case 'T':
        if (waiting) {
            deadline = xTaskGetTickCount() + pdMS_TO_TICKS(REPLY_TIMEOUT_MS);
            show_status(thought_phone ? "Organizing thought..." : research_phone ? "Researching sources..." : "Waiting for answer...");
        }
        break;
    case '!':
        if (!waiting) return;
        waiting = receiving = false;
        show_status(len && p[0] == 1 ? "No speech detected" : research_phone ? "See Android app" : "PC error; see companion");
        break;
    }
}

static esp_err_t IRAM_ATTR light_sleep_exit_cb(int64_t sleep_time_us, void *arg)
{
    (void)arg;
    // PM also calls this when it skips sleep. The previous wake cause is still
    // visible in that case and must not be interpreted as another button press.
    if (sleep_time_us <= 0) return ESP_OK;
    // Keep diagnostics in retained RAM. No logging or task wake on timer exits.
    wake_trace.light_exits++;
    // IDF calls this after esp_light_sleep_start returns. Timer-only wakes
    // (including ADC polling) must not run the full application loop.
    const uint32_t causes = esp_sleep_get_wakeup_causes();
    if (!(causes & BIT(ESP_SLEEP_WAKEUP_GPIO))) return ESP_OK;
    light_key_causes = causes;
    if (app_task) xTaskNotifyGive(app_task);
    return ESP_OK;
}

static void key_cb(bsp_btn_t button, bsp_btn_ev_t action, void *user)
{
    (void)user;
    if (action != BSP_BTN_LONG && action != BSP_BTN_PRESS && action != BSP_BTN_RELEASE) return;
    const key_event_t key = {.key = button, .action = action};
    if (xQueueSend(keys, &key, 0) == pdTRUE) xTaskNotifyGive(app_task);
}

void app_main(void)
{
    app_task = xTaskGetCurrentTaskHandle();
    const uint32_t wake_causes = esp_sleep_get_wakeup_causes();
    const esp_reset_reason_t reset = esp_reset_reason();
    if (reset == ESP_RST_POWERON || wake_trace.magic != WAKE_TRACE_MAGIC)
        memset(&wake_trace, 0, sizeof(wake_trace));
    wake_trace.magic = WAKE_TRACE_MAGIC;
    wake_trace.stage_before_reset = wake_trace.stage;
    wake_trace.stage = WAKE_BOOT;
    wake_trace.reset = reset;
    wake_trace.boots++;
    const bool slept = standby_state.sleep_entries != 0;
    const bool from_sleep = reset == ESP_RST_DEEPSLEEP;
    const bool standby_wake = from_sleep && (wake_causes & BIT(ESP_SLEEP_WAKEUP_GPIO)) &&
                              power_key_wake_confirmed(bsp_button_wake_samples());
    if (standby_wake) wake_trace.gpio_deep++;
    // A transient wake must also stay dark when a charger or USB host is present.
    const bool standby_restart = (reset == ESP_RST_SW && standby_state.shutting_down) ||
                                 (from_sleep && !standby_wake);
    const bool silent_boot = power_boot_stays_dark(usb_serial_jtag_is_connected(), standby_restart,
                                                   standby_wake);
    standby_state.last_wakeup = wake_causes;
    standby_state.last_reset = reset;
    if (slept) {
        if (standby_wake) standby_state.gpio_wakes++;
        else if (!standby_restart) standby_state.other_wakes++;
    }
    standby_state.shutting_down = false;
    if (slept) {
        clock_offset = standby_state.clock_offset;
        alarm_checked = standby_state.alarm_checked;
        ESP_LOGI(TAG, "Standby boot: causes=0x%lx reset=%d entries=%lu gpio=%lu other=%lu",
                 (unsigned long)wake_causes, reset, (unsigned long)standby_state.sleep_entries,
                 (unsigned long)standby_state.gpio_wakes, (unsigned long)standby_state.other_wakes);
        if (standby_wake) ESP_LOGI(TAG, "Function-key wake confirmed; restoring the saved page");
        if (from_sleep) ESP_LOGI(TAG, "Early key samples: 0x%x", bsp_button_wake_samples());
    }
    if (standby_state.light_gpio_wakes) {
        ESP_LOGI(TAG, "Light-sleep history: gpio=%lu causes=0x%lx key_mv=%d",
                 (unsigned long)standby_state.light_gpio_wakes,
                 (unsigned long)standby_state.last_light_wakeup, standby_state.last_light_key_mv);
    }
    // The display starts with zero backlight duty. Acquire the light-sleep
    // lock only once the application makes a prepared frame visible.
    keys = xQueueCreate(12, sizeof(key_event_t));
    packets = xQueueCreate(12, sizeof(packet_t));
    if (!keys || !packets || bsp_display_init() != ESP_OK) {
        ESP_LOGE(TAG, "Display or event queue unavailable");
        return;
    }
    lv_display_t *display = bsp_lvgl_init();
    if (!display || !create_screen(display)) return;
    set_screen_level(SCREEN_IDLE_OFF);
    if (esp_pm_lock_create(ESP_PM_NO_LIGHT_SLEEP, 0, "lit_screen", &lit_screen_lock) != ESP_OK)
        ESP_LOGW(TAG, "Could not lock light sleep while the screen is lit");
    else if (screen_level == SCREEN_IDLE_BRIGHT)
        esp_pm_lock_acquire(lit_screen_lock);
    if (bsp_button_init(key_cb, NULL) != ESP_OK) {
        show_status("Buttons unavailable");
        return;
    }
    const bool gpio_light_wakeup = bsp_button_enable_light_sleep_wakeup() == ESP_OK;
    standby_state.last_key_mv = bsp_button_read_mv();
    ESP_LOGI(TAG, "Boot input: reset=%d key_mv=%d usb=%d dark=%d", reset,
             standby_state.last_key_mv, usb_serial_jtag_is_connected(), silent_boot);
    bool ignore_wake_press = standby_wake &&
                             standby_state.last_key_mv < BSP_BTN_MV_RELEASED_MIN;
    audio_ready = bsp_audio_init() == ESP_OK;
    if (audio_ready) bsp_audio_sleep();
    const esp_err_t gauge_result = bsp_battery_init();
    const bool gauge = gauge_result == ESP_OK || gauge_result == ESP_ERR_TIMEOUT;
    if (!setup_ble()) {
        show_status("Bluetooth unavailable");
        return;
    }
    thought_storage = thought_store_init();
    backup_available = thought_storage && thought_backup_init();
    offline_loaded = backup_available && offline_load();
    if (backup_available && !offline_loaded) ESP_LOGE(TAG, "Offline checklist queue could not be restored");
    if (backup_available && thought_backup_count()) {
        const unsigned saved_page = standby_wake && slept ? standby_state.page_index : 0;
        show_backup_page(saved_page < thought_backup_count() ? saved_page : 0);
    }
    else if (thought_storage) draw();
    if (!thought_storage && !voice_network_start(cloud_receive)) ESP_LOGW(TAG, "Wi-Fi setup unavailable");
    // Automatic light sleep resumes the interrupted task instead of app_main().
    // Register the exit notification before allowing the first sleep, so every
    // GPIO wake can notify the application while the key driver debounces.
    const esp_pm_config_t power = {.max_freq_mhz = CONFIG_ESP_DEFAULT_CPU_FREQ_MHZ,
                                   .min_freq_mhz = 40, .light_sleep_enable = gpio_light_wakeup && lit_screen_lock};
    esp_pm_sleep_cbs_register_config_t sleep_cbs = {.exit_cb = light_sleep_exit_cb};
    esp_err_t pm_result = power.light_sleep_enable ? esp_pm_light_sleep_register_cbs(&sleep_cbs) : ESP_OK;
    if (pm_result == ESP_OK) pm_result = esp_pm_configure(&power);
    if (pm_result != ESP_OK) ESP_LOGW(TAG, "Automatic standby unavailable: %s", esp_err_to_name(pm_result));
    bool was_linked = false;
    bool was_research = false;
    bool was_thought = false;
    unsigned old_passkey = 0, old_epoch = 0;
    voice_network_state_t previous_wifi = VOICE_NET_OFF;
    TickType_t battery_at = 0;
    bool battery_host = false;
    TickType_t usb_trace_since = 0;
    bool trace_pending = false, trace_usb_host = false;
    TickType_t last_activity = xTaskGetTickCount();
    TickType_t last_transfer_packet = last_activity;
    // Bring up the page and peripherals before enabling the first frame. A
    // short deep-sleep wake press can finish before the ADC starts polling.
    bool screen_wake_pending = !silent_boot && screen_level == SCREEN_IDLE_OFF;
    for (;;) {
        if (light_key_causes) {
            standby_state.last_light_wakeup = light_key_causes;
            light_key_causes = 0;
            standby_state.light_gpio_wakes++;
            wake_trace.gpio_light++;
            standby_state.last_light_key_mv = bsp_button_read_mv();
            // The GPIO edge only wakes the CPU. Let the normal debounced
            // BSP_BTN_PRESS path below wake the screen, including queued presses.
        }
        voice_network_status_t wifi = voice_network_status();
        if (!ble_linked()) research_phone = thought_phone = false;
        bool use_cloud = !research_phone && wifi.state == VOICE_NET_CLOUD &&
                         (cloud_route || (!recording && !waiting));
        bool route_changed = cloud_route != use_cloud;
        cloud_route = use_cloud;
        bool connected = linked();
        unsigned code = atomic_load(&passkey), epoch = atomic_load(&link_epoch);
        if (old_epoch != epoch) {
            thought_backup_abort();
            backup_receiving = false;
            offline_sending = false;
            wifi_query_active = false;
            clear_provisioning();
        }
        if (was_linked != connected || route_changed || was_research != research_phone ||
            was_thought != thought_phone || (!use_cloud && old_epoch != epoch)) {
            was_linked = connected;
            was_research = research_phone;
            was_thought = thought_phone;
            thought_menu = false;
            checklist_mode = checklist_menu = false;
            keys_down = keys_held = 0;
            old_epoch = epoch;
            waiting = receiving = false;
            sync_slot = -1;
            if (!thought_storage || research_view != PAGE_THOUGHT_DECK ||
                (!connected && thought_backup_has_snapshot() && !thought_backup_count())) {
                clear_cache();
                total = 0;
                follow_view = false;
                research_view = 0;
                research_landscape = false;
                checklist_items = 0;
            }
            if (recording && !file_recording) finish_record(false);
            show_status(connected ? "Ready" : "Tap with Android to connect");
            if (!connected && thought_backup_count()) {
                // Offline edits must target the exact durable snapshot, not a
                // newer phone page whose backup transfer may have been interrupted.
                unsigned index = page_index < thought_backup_count() ? page_index : 0;
                show_backup_page(index);
            }
            if (connected) {
                const uint8_t checklist_version = 4;
                if (thought_phone) send_packet('v', &checklist_version, 1);
                command('H', thought_phone ? (PAGE_CHECKLIST | PAGE_GRAY | (thought_storage ? (backup_available ? 63 : 31) : 15)) :
                                           research_phone ? 3 : 1);
            }
        }
        if (!connected && previous_wifi != wifi.state) {
            if (wifi.state == VOICE_NET_JOINING) show_status("Joining Wi-Fi...");
            else if (wifi.state == VOICE_NET_WIFI) show_status("Wi-Fi ready, connecting service");
            else if (wifi.state == VOICE_NET_FAILED) show_status("Wi-Fi failed; open Windows");
            else if (wifi.state == VOICE_NET_OFF) show_status("Connect with the Android app");
        }
        previous_wifi = wifi.state;
        old_epoch = epoch;
        if (!recording && wifi_query_active && ble_linked() &&
            (wifi.state != last_report.state || wifi.ipv4 != last_report.ipv4 || wifi.reason != last_report.reason))
            wifi_report(wifi_query, wifi);
        if (old_passkey != code) { old_passkey = code; draw(); }
        key_event_t key;
        while (xQueueReceive(keys, &key, 0) == pdTRUE) {
            last_activity = xTaskGetTickCount();
            if (key.action == BSP_BTN_PRESS) advertising_activity();
            if (ignore_wake_press && key.action == BSP_BTN_PRESS) wake_keys |= 1u << key.key;
            if (key.action == BSP_BTN_RELEASE) ignore_wake_press = false;
            handle_key(key);
            if (key.action == BSP_BTN_PRESS && screen_level == SCREEN_IDLE_OFF) {
                wake_trace.dark_presses++;
                screen_wake_pending = true;
            }
        }
        if (ignore_wake_press && !wake_keys && bsp_button_read_mv() >= BSP_BTN_MV_RELEASED_MIN)
            ignore_wake_press = false;
        if (screen_wake_pending) {
            set_screen_level(SCREEN_IDLE_BRIGHT);
            // A contended LVGL lock or failed panel command must leave the
            // request pending. Start the idle timeout when the display is lit.
            screen_wake_pending = screen_level == SCREEN_IDLE_OFF;
            if (!screen_wake_pending) {
                last_activity = xTaskGetTickCount();
                battery_at = last_activity;
            }
        }
        packet_t pkt;
        for (unsigned i = 0; i < 8 && xQueueReceive(packets, &pkt, 0) == pdTRUE; i++) {
            if (screen_idle_packet_activity(pkt.data[0]))
                sleep_idle_since = last_transfer_packet = xTaskGetTickCount();
            handle_rx(&pkt);
        }
        const uint8_t ok_mask = 1u << BSP_BTN_OK;
        if ((thought_phone || (thought_storage && !linked())) && (keys_down & ok_mask) && !(keys_held & ok_mask) &&
            xTaskGetTickCount() - ok_pressed_at >= pdMS_TO_TICKS(1000)) {
            keys_held |= ok_mask;
            thought_menu = false;
            checklist_mode = checklist_menu = false;
            if (!waiting || sync_slot >= 0) {
                if (sync_slot >= 0) { send_packet('X', NULL, 0); sync_slot = -1; }
                start_record();
            }
        }
        if (recording) record_chunk();
        TickType_t now = xTaskGetTickCount();
        const time_t wall_time = time(NULL);
        update_clock(wall_time);
        if (check_reminders(wall_time)) last_activity = now;
        // Keep the recording prompt and pairing PIN readable throughout the interaction.
        const bool needs_display = recording || keys_down || atomic_load(&passkey);
        const bool interactive = needs_display || ringing;
        if (interactive) last_activity = now;
        if (screen_level != SCREEN_IDLE_OFF || needs_display) {
            const screen_idle_level_t target =
                screen_idle_level(now, last_activity, pdMS_TO_TICKS(SCREEN_OFF_MS), interactive);
            if (target == SCREEN_IDLE_OFF) set_screen_level(SCREEN_IDLE_OFF);
            else if (screen_level == SCREEN_IDLE_OFF) screen_wake_pending = true;
        }
        if (offline_notice_until && (int32_t)(now - offline_notice_until) >= 0) {
            offline_notice_until = 0;
            draw();
        }
        sync_recording(now);
        sync_offline_operations(now);
        if (screen_level != SCREEN_IDLE_BRIGHT && !interactive && !waiting && sync_slot < 0)
            thought_store_prepare_step();
        if (waiting && (int32_t)(now - deadline) >= 0) {
            next_request();
            sync_slot = -1;
            waiting = false;
            show_status("Request timed out");
        }
        if ((receiving || backup_receiving) &&
            now - last_transfer_packet >= pdMS_TO_TICKS(TRANSFER_IDLE_TIMEOUT_MS)) {
            if (backup_receiving) thought_backup_abort();
            receiving = backup_receiving = false;
        }
        const bool usb_host = usb_serial_jtag_is_connected();
        if (usb_host != trace_usb_host) {
            trace_usb_host = usb_host;
            usb_trace_since = now;
            trace_pending = usb_host;
        }
        // Give the USB serial monitor time to reopen after enumeration.
        if (trace_pending && now - usb_trace_since >= pdMS_TO_TICKS(2000)) {
            trace_pending = false;
            if (from_sleep) ESP_LOGI(TAG, "Early key samples: 0x%x", bsp_button_wake_samples());
            ESP_LOGI(TAG, "Sleep trace: dark=%lu light_exits=%lu deep_attempts=%lu deep_starts=%lu",
                     (unsigned long)wake_trace.dark_transitions, (unsigned long)wake_trace.light_exits,
                     (unsigned long)wake_trace.deep_attempts, (unsigned long)wake_trace.deep_starts);
            ESP_LOGI(TAG, "Wake trace: boots=%lu reset=%d previous=%d stage=%d keys=%lu light=%lu deep=%lu bright=%lu display_err=0x%x",
                     (unsigned long)wake_trace.boots, wake_trace.reset, wake_trace.stage_before_reset,
                     wake_trace.stage, (unsigned long)wake_trace.dark_presses, (unsigned long)wake_trace.gpio_light,
                     (unsigned long)wake_trace.gpio_deep, (unsigned long)wake_trace.visible,
                     (unsigned)wake_trace.display_error);
        }
        if (!recording && !ringing && (usb_host != battery_host || (int32_t)(now - battery_at) >= 0)) {
            update_battery(now, gauge, usb_host);
            battery_host = usb_host;
            battery_at = now + pdMS_TO_TICKS(power_battery_sample_ms(screen_level == SCREEN_IDLE_OFF));
        }
        if (ringing) play_reminder_chunk();
        update_advertising(now);
        update_connection_params(now, last_activity, interactive || backup_receiving || offline_sending ||
                                 receiving || waiting || sync_slot >= 0);
        const unsigned hold = (usb_host ? 1 : 0) | (interactive ? 2 : 0) | (wake_keys ? 4 : 0) |
                              (backup_receiving ? 8 : 0) | (receiving ? 16 : 0) |
                              (waiting ? 32 : 0) | (sync_slot >= 0 ? 64 : 0) | (offline_sending ? 128 : 0);
        const bool busy = hold != 0 || screen_wake_pending;
        static unsigned logged_hold = UINT32_MAX;
        if (screen_level == SCREEN_IDLE_OFF && hold != logged_hold) {
            ESP_LOGI(TAG, "Standby hold mask: 0x%02x", hold);
            logged_hold = hold;
        }
        if (busy) sleep_idle_since = now;
        if (thought_storage && screen_idle_can_sleep(xTaskGetTickCount(), sleep_idle_since,
                pdMS_TO_TICKS(DEEP_SLEEP_AFTER_OFF_MS), screen_level, busy))
            enter_standby();

        if (!recording && !ringing && !uxQueueMessagesWaiting(packets)) {
            const bool fast = screen_wake_pending || keys_down || sync_slot >= 0 || receiving || backup_receiving;
            ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(
                power_main_loop_wait_ms(screen_level == SCREEN_IDLE_OFF, fast)));
        }
    }
}
