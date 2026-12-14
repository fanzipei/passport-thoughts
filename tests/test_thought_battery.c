#include <assert.h>
#include "thought_battery.h"

int main(void)
{
    thought_battery_t battery = {0};
    assert(thought_battery_update(&battery, -1, -1, false, false) == -1);
    assert(thought_battery_update(&battery, 50 * 256, 3850, false, false) == 50);
    thought_battery_update(&battery, 50 * 256, 3850, false, false);
    assert(thought_battery_update(&battery, 90 * 256, 4100, false, false) == 50);
    assert(!battery.charging);
    for (int i = 0; i < 10; i++)
        thought_battery_update(&battery, 50 * 256 + 24 * i, 3850 + 6 * i, false, false);
    assert(battery.charging);
    for (int i = 0; i < 7; i++)
        thought_battery_update(&battery, 50 * 256 + 100, 3835, false, false);
    assert(!battery.charging);
    assert(thought_battery_update(&battery, 65 * 256, 3900, true, true) <= 52);
    assert(thought_battery_update(&battery, -1, -1, true, false) >= 50);
    assert(thought_battery_update(&battery, -1, -1, true, false) >= 50);
    assert(thought_battery_update(&battery, -1, -1, true, false) == -1);
    thought_battery_t usb = {0};
    for (int i = 0; i < 8; i++)
        thought_battery_update(&usb, 19997 + 34 * i, 4136 + 5 * i / 6, true, false);
    assert(usb.charging);
    thought_battery_update(&usb, 20235, 4137, false, false);
    assert(!usb.charging);

    thought_battery_t bank = {0};
    for (int i = 0; i < 4; ++i)
        thought_battery_update(&bank, 90 * 256 + 8 * i, 4110, false, false);
    assert(bank.charging);
    thought_battery_update(&bank, 90 * 256 + 20, 4108, false, false);
    thought_battery_update(&bank, 90 * 256 + 16, 4106, false, false);
    assert(!bank.charging);
    for (int i = 0; i < 10; ++i)
        thought_battery_update(&bank, 90 * 256, 4106 + i * 5, false, false);
    assert(!bank.charging);
    thought_battery_update(&bank, 96 * 256, 4180, false, true);
    assert(!bank.charging);

    thought_battery_t recovered = {0};
    assert(thought_battery_update(&recovered, 3 * 256, 4160, true, false) == 3);
    assert(thought_battery_update(&recovered, 96 * 256, 4163, true, false) == 3);
    assert(thought_battery_update(&recovered, 97 * 256, 4162, true, false) < 10);
    assert(thought_battery_update(&recovered, 98 * 256, 4164, true, false) == 97);
    assert(thought_battery_update(&recovered, -1, -1, true, false) == 97);
    assert(thought_battery_update(&recovered, -1, -1, true, false) == 97);
    assert(thought_battery_update(&recovered, -1, -1, true, false) == -1);
    assert(recovered.count == 0);
    assert(thought_battery_update(&recovered, 99 * 256, 4165, true, false) == 97);
}
