#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define VOICE_PACKET_MAX 244

typedef struct {
    char ssid[33];
    char password[65];
    char gateway[160];
    char token[97];
} voice_network_config_t;

typedef enum {
    VOICE_NET_OFF, VOICE_NET_JOINING, VOICE_NET_WIFI, VOICE_NET_CLOUD, VOICE_NET_FAILED,
} voice_network_state_t;

typedef struct {
    voice_network_state_t state;
    uint32_t ipv4;
    uint8_t reason;
} voice_network_status_t;

// Callback runs on the WebSocket task and must only enqueue the packet.
typedef bool (*voice_network_receive_t)(const uint8_t *, size_t);
bool voice_network_start(voice_network_receive_t receive);
bool voice_network_apply(const voice_network_config_t *config);
bool voice_network_forget(void);
voice_network_status_t voice_network_status(void);
bool voice_network_send(const uint8_t *packet, size_t length);
