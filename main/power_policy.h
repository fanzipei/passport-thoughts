#pragma once

#include <stdbool.h>
#include <stdint.h>

#define POWER_SCREEN_BRIGHTNESS 55
#define POWER_SCREEN_REFRESH_MS 100
#define POWER_SCREEN_OFF_MS 20000
#define POWER_DEEP_SLEEP_AFTER_OFF_MS 60000
#define POWER_FAST_ADVERTISING_MS 15000
#define POWER_CONNECTION_IDLE_AFTER_MS 10000

typedef struct {
    uint16_t min, max;
} power_advertising_interval_t;

typedef struct {
    uint16_t min, max, latency, timeout;
} power_connection_params_t;

// Fast discovery follows boot, key activity and disconnect. Long-idle advertising
// uses about one second between packets until the next explicit activity window.
static inline power_advertising_interval_t power_advertising_interval(bool fast)
{
    return fast ? (power_advertising_interval_t){400, 480} :
                  (power_advertising_interval_t){1600, 1920};
}

static inline bool power_advertising_fast(uint32_t now, uint32_t fast_until)
{
    return (int32_t)(now - fast_until) < 0;
}

// Audio and bulk transfers retain short connection intervals. Idle connections
// trade at most a few hundred milliseconds of latency for less radio activity.
static inline power_connection_params_t power_connection_params(bool fast)
{
    return fast ? (power_connection_params_t){24, 40, 0, 400} :
                  (power_connection_params_t){80, 120, 3, 600};
}

static inline bool power_connection_fast(uint32_t now, uint32_t last_activity,
                                         uint32_t idle_after, bool active)
{
    return active || now - last_activity < idle_after;
}

static inline uint32_t power_battery_sample_ms(bool screen_off)
{
    return screen_off ? 30000 : 5000;
}

static inline uint32_t power_main_loop_wait_ms(bool screen_off, bool fast)
{
    return fast ? 15 : screen_off ? 1000 : 250;
}

// Confirm a sustained low across the final two early samples. The first
// reading may precede pad stabilization, especially on a cold board.
static inline bool power_key_wake_confirmed(uint32_t samples)
{
    return (samples & 3u) == 3u;
}

// USB boot may show the prepared frame immediately. On battery, only the durable
// confirmed key-wake record may light it: a short physical press can end before the
// display and ADC button driver finish initializing, so requiring a second,
// debounced press event would intermittently leave the woken device dark.
static inline bool power_boot_stays_dark(bool usb_host, bool standby_restart, bool key_wake)
{
    return !key_wake && (standby_restart || !usb_host);
}
