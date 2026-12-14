#pragma once

#include <stdbool.h>
#include <stdlib.h>

#define THOUGHT_BATTERY_WINDOW 7

typedef struct {
    int soc_q8, mv;
} thought_battery_sample_t;

typedef struct {
    thought_battery_sample_t window[THOUGHT_BATTERY_WINDOW];
    unsigned next, count, misses;
    int estimate_q8;
    bool host, charging, ready;
    unsigned rising, falling, flat;
} thought_battery_t;

static inline int thought_battery_median(int a, int b, int c)
{
    if (a > b) { int swap = a; a = b; b = swap; }
    return c < a ? a : c > b ? b : c;
}

// Use the gauge's chemistry profile for SOC. Voltage trends only provide
// evidence for the charging icon. Screen-off samples are farther apart.
static inline int thought_battery_update(thought_battery_t *battery, int soc_q8, int mv, bool host, bool gap)
{
    if (gap || battery->host != host) {
        battery->next = battery->count = 0;
        battery->rising = battery->falling = battery->flat = 0;
        battery->charging = false;
    }
    battery->host = host;
    if (soc_q8 < 0 || soc_q8 > 100 * 256 || mv < 2500 || mv > 4600) {
        if (battery->misses < 3) battery->misses++;
        if (battery->misses == 3) {
            battery->next = battery->count = 0;
            battery->rising = battery->falling = battery->flat = 0;
            battery->charging = false;
            return -1;
        }
        return battery->ready ? (battery->estimate_q8 + 128) / 256 : -1;
    }
    battery->misses = 0;
    const unsigned next = battery->next;
    const thought_battery_sample_t baseline = battery->window[next];
    battery->window[next] = (thought_battery_sample_t){soc_q8, mv};
    battery->next = (next + 1) % THOUGHT_BATTERY_WINDOW;
    if (!battery->ready) {
        battery->estimate_q8 = soc_q8;
        battery->ready = true;
    }
    if (!host && battery->count) {
        // A power bank has no USB host. Require repeated SOC gains, never
        // a voltage rebound alone or a single jump after gauge calibration.
        const thought_battery_sample_t prev = battery->window[(next + THOUGHT_BATTERY_WINDOW - 1) % THOUGHT_BATTERY_WINDOW];
        const int gain = soc_q8 - prev.soc_q8;
        if (gain > 0 && gain <= 3 * 256 && mv >= prev.mv - 6) {
            battery->rising++;
            battery->flat = battery->falling = 0;
        } else if (gain < 0 || mv < prev.mv - 6 || gain > 3 * 256) {
            battery->falling++;
            battery->rising = battery->flat = 0;
        } else if (++battery->flat >= THOUGHT_BATTERY_WINDOW) {
            battery->rising = 0;
        }
        if (battery->rising >= 3) battery->charging = true;
        if (battery->falling >= 2 || battery->flat >= THOUGHT_BATTERY_WINDOW || mv < prev.mv - 30)
            battery->charging = false;
    }
    if (battery->count >= 2) {
        const thought_battery_sample_t previous = battery->window[(next + THOUGHT_BATTERY_WINDOW - 1) % THOUGHT_BATTERY_WINDOW];
        const thought_battery_sample_t earlier = battery->window[(next + THOUGHT_BATTERY_WINDOW - 2) % THOUGHT_BATTERY_WINDOW];
        const int filtered_soc = thought_battery_median(soc_q8, previous.soc_q8, earlier.soc_q8);
        const int filtered_mv = thought_battery_median(mv, previous.mv, earlier.mv);
        int delta = filtered_soc - battery->estimate_q8;
        // Resync after three consistent samples when the gauge corrects an
        // initial estimate. An isolated SOC jump still goes through the median.
        if (abs(delta) >= 8 * 256 &&
            abs(soc_q8 - filtered_soc) <= 3 * 256 &&
            abs(previous.soc_q8 - filtered_soc) <= 3 * 256 &&
            abs(earlier.soc_q8 - filtered_soc) <= 3 * 256) {
            battery->estimate_q8 = filtered_soc;
            delta = 0;
        }
        int step = delta / 4;
        if (step > 256) step = 256;
        if (step < -256) step = -256;
        battery->estimate_q8 += step;
        if (filtered_soc >= 100 * 256 - 8 && battery->estimate_q8 >= 100 * 256 - 128)
            battery->estimate_q8 = 100 * 256;
        if (battery->count == THOUGHT_BATTERY_WINDOW) {
            const int rise = filtered_mv - baseline.mv, gain = filtered_soc - baseline.soc_q8;
            const bool sustained = host ? gain >= 128 && rise >= 0 : gain >= 160 && rise >= 4;
            const bool fast_rise = gain >= (host ? 32 : 64) && rise >= (host ? 12 : 25);
            if ((host && filtered_soc >= 100 * 256 - 128) || (rise <= -20 && gain <= 0) || gain <= -128 ||
                (!host && battery->falling >= 2))
                battery->charging = false;
            else if (sustained || fast_rise) battery->charging = true;
        }
    }
    if (battery->count < THOUGHT_BATTERY_WINDOW) battery->count++;
    return (battery->estimate_q8 + 128) / 256;
}
