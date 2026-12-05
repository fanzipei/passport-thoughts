#include "reminder_tone.h"
#include <assert.h>
#include <stdio.h>

int main(void)
{
    assert(reminder_tone_volume(0) == 90);
    assert(reminder_tone_volume(REMINDER_LOOP_SAMPLES) == 90);
    assert(reminder_tone_volume(2 * REMINDER_LOOP_SAMPLES - 1) == 90);
    assert(reminder_tone_volume(2 * REMINDER_LOOP_SAMPLES) == 91);
    assert(reminder_tone_volume(4 * REMINDER_LOOP_SAMPLES) == 92);
    assert(reminder_tone_volume(REMINDER_SAMPLE_COUNT - 1) == 97);
    assert(reminder_tone_volume(UINT32_MAX) == 100);
    assert(!reminder_tone_timed_out(994, 1000, 30000));
    assert(!reminder_tone_timed_out(1000, 1000, 30000));
    assert(!reminder_tone_timed_out(30999, 1000, 30000));
    assert(reminder_tone_timed_out(31000, 1000, 30000));
    assert(!reminder_tone_timed_out(1, UINT32_MAX, 30000));
    assert(reminder_tone_timed_out(29999, UINT32_MAX, 30000));
    assert(reminder_tone_sample(0) == 0);
    assert(reminder_tone_sample(1) > 0 && reminder_tone_sample(1) < 100);
    const unsigned notes[][2] = {{0, 2880}, {3360, 6240}, {6720, 13120}};
    for (unsigned n = 0; n < 3; n++) {
        unsigned voiced = 0;
        for (unsigned i = notes[n][0]; i < notes[n][1]; i++) {
            const int16_t sample = reminder_tone_sample(i);
            assert(sample >= -6000 && sample <= 6000);
            if (sample) voiced++;
            assert(sample == reminder_tone_sample(i + 2 * REMINDER_SAMPLE_RATE));
        }
        assert(voiced > 2000);
        assert(reminder_tone_sample(notes[n][1]) == 0);
    }
    assert(reminder_tone_sample(2 * REMINDER_SAMPLE_RATE - 1) == 0);
    assert(reminder_tone_sample(REMINDER_SAMPLE_COUNT - 2 * REMINDER_SAMPLE_RATE + 200) != 0);
    assert(reminder_tone_sample(REMINDER_SAMPLE_COUNT + 200) == 0);
    puts("Reminder melody: three notes, soft attack, repeat and duration PASS");
}
