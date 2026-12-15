#include "power_policy.h"
#include <assert.h>
#include <stdio.h>

int main(void)
{
    _Static_assert(POWER_SCREEN_BRIGHTNESS >= 45 && POWER_SCREEN_BRIGHTNESS <= 60,
                   "readable reduced brightness");
    _Static_assert(POWER_SCREEN_OFF_MS >= 15000 && POWER_SCREEN_OFF_MS <= 20000,
                   "short reading idle window");
    _Static_assert(POWER_DEEP_SLEEP_AFTER_OFF_MS >= 30000 &&
                   POWER_DEEP_SLEEP_AFTER_OFF_MS <= 60000, "bounded dark idle window");

    power_advertising_interval_t fast_adv = power_advertising_interval(true);
    power_advertising_interval_t slow_adv = power_advertising_interval(false);
    assert(fast_adv.min == 400 && fast_adv.max == 480);
    assert(slow_adv.min == 1600 && slow_adv.max == 1920);
    assert(power_advertising_fast(14999, 15000));
    assert(!power_advertising_fast(15000, 15000));
    assert(power_advertising_fast(UINT32_MAX - 499, 500));
    assert(!power_advertising_fast(500, 500));
    assert(!power_advertising_fast(501, 500));

    power_connection_params_t fast_conn = power_connection_params(true);
    power_connection_params_t idle_conn = power_connection_params(false);
    assert(fast_conn.min == 24 && fast_conn.max == 40 && fast_conn.latency == 0);
    assert(idle_conn.min == 80 && idle_conn.max == 120 && idle_conn.latency == 3);
    // Supervision timeout uses 10 ms units and must exceed twice the maximum
    // effective 1.25 ms connection interval, including peripheral latency.
    assert(idle_conn.timeout * 10 > idle_conn.max * (idle_conn.latency + 1) * 5 / 2);
    assert(power_connection_fast(9999, 0, 10000, false));
    assert(!power_connection_fast(10000, 0, 10000, false));
    assert(power_connection_fast(50000, 0, 10000, true));
    assert(power_connection_fast(1, UINT32_MAX - 999, 10000, false));

    assert(power_battery_sample_ms(false) == 5000);
    assert(power_battery_sample_ms(true) == 30000);
    assert(power_main_loop_wait_ms(false, false) == 250);
    assert(power_main_loop_wait_ms(true, false) == 1000);
    assert(power_main_loop_wait_ms(true, true) == 15);
    for (unsigned samples = 0; samples < 8; samples++)
        assert(power_key_wake_confirmed(samples) == (samples == 3 || samples == 7));
    assert(!power_boot_stays_dark(true, false, false));
    assert(power_boot_stays_dark(true, true, false));
    assert(power_boot_stays_dark(false, false, false));
    assert(power_boot_stays_dark(false, true, false));
    // The wake cause survives even when a short key press has already been released.
    assert(!power_boot_stays_dark(false, false, true));
    assert(!power_boot_stays_dark(true, false, true));
    puts("Power policy: display, advertising, connection, sampling and wrap PASS");
}
