#include "screen_idle.h"
#include <assert.h>
#include <stdio.h>

int main(void)
{
    assert(screen_idle_level(20000, 0, 30000, false) == SCREEN_IDLE_BRIGHT);
    assert(screen_idle_level(29999, 0, 30000, false) == SCREEN_IDLE_BRIGHT);
    assert(screen_idle_level(30000, 0, 30000, false) == SCREEN_IDLE_OFF);
    assert(screen_idle_level(75000, 0, 30000, true) == SCREEN_IDLE_BRIGHT);
    assert(screen_idle_level(75000, 75000, 30000, false) == SCREEN_IDLE_BRIGHT);
    assert(screen_idle_level(20000, UINT32_MAX - 9999, 30000, false) == SCREEN_IDLE_OFF);
    assert(!screen_idle_can_sleep(149999, 30000, 120000, SCREEN_IDLE_OFF, false));
    assert(screen_idle_can_sleep(150000, 30000, 120000, SCREEN_IDLE_OFF, false));
    assert(!screen_idle_can_sleep(150000, 30000, 120000, SCREEN_IDLE_OFF, true));
    assert(!screen_idle_can_sleep(150000, 30000, 120000, SCREEN_IDLE_BRIGHT, false));
    assert(!screen_idle_can_sleep(150000, 30001, 120000, SCREEN_IDLE_OFF, false));
    assert(screen_idle_can_sleep(110000, UINT32_MAX - 9999, 120000, SCREEN_IDLE_OFF, false));
    uint8_t wake = 0;
    assert(screen_idle_wake_only(&wake, 4, true, false, SCREEN_IDLE_OFF));
    assert(screen_idle_wake_only(&wake, 4, false, false, SCREEN_IDLE_BRIGHT));
    assert(screen_idle_wake_only(&wake, 4, false, true, SCREEN_IDLE_BRIGHT));
    assert(!screen_idle_wake_only(&wake, 4, true, false, SCREEN_IDLE_BRIGHT));
    // The long press that switches off the display is consumed through release.
    wake = 1;
    assert(screen_idle_wake_only(&wake, 1, false, true, SCREEN_IDLE_OFF));
    assert(wake == 0);
    assert(screen_idle_wake_only(&wake, 1, true, false, SCREEN_IDLE_OFF));
    assert(screen_idle_wake_only(&wake, 1, false, false, SCREEN_IDLE_BRIGHT));
    assert(screen_idle_wake_only(&wake, 1, false, true, SCREEN_IDLE_BRIGHT));
    assert(!screen_idle_packet_activity('t'));
    assert(!screen_idle_packet_activity('M'));
    assert(!screen_idle_packet_activity('V'));
    assert(screen_idle_packet_activity('j'));
    assert(screen_idle_packet_activity('k'));
    assert(screen_idle_packet_activity('Y'));
    assert(screen_idle_packet_activity('S'));
    puts("Screen standby: deadlines, background filtering, interaction, wake and wrap PASS");
}
