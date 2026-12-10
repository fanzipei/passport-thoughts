#pragma once

#include <stdbool.h>
#include <stdint.h>

typedef enum {
    SCREEN_IDLE_BRIGHT,
    SCREEN_IDLE_OFF,
} screen_idle_level_t;

// Ignore every event belonging to the press that woke a dark display.
static inline bool screen_idle_wake_only(uint8_t *wake_keys, uint8_t key_mask, bool press, bool release,
                                         screen_idle_level_t level)
{
    if (press && level == SCREEN_IDLE_OFF) *wake_keys |= key_mask;
    if (!(*wake_keys & key_mask)) return false;
    if (release) *wake_keys &= ~key_mask;
    return true;
}

// Clock synchronization, connection announcements and status polls are background
// maintenance, not a reason to postpone standby. Real transfers and user commands
// still refresh the idle deadline.
static inline bool screen_idle_packet_activity(uint8_t type)
{
    return type != 't' && type != 'M' && type != 'V';
}

// Tick subtraction remains valid across one wrap. Inputs must use the same clock.
static inline screen_idle_level_t screen_idle_level(uint32_t now, uint32_t last_activity,
                                                    uint32_t off_at, bool interactive)
{
    const uint32_t inactive = now - last_activity;
    if (interactive) return SCREEN_IDLE_BRIGHT;
    if (inactive >= off_at) return SCREEN_IDLE_OFF;
    return SCREEN_IDLE_BRIGHT;
}

static inline bool screen_idle_can_sleep(uint32_t now, uint32_t idle_since, uint32_t after_off,
                                         screen_idle_level_t level, bool busy)
{
    return level == SCREEN_IDLE_OFF && !busy && now - idle_since >= after_off;
}
