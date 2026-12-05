#pragma once

#include <stdbool.h>
#include <stdint.h>

#define REMINDER_SAMPLE_RATE 16000u
#define REMINDER_DURATION_MS 30000u
#define REMINDER_SAMPLE_COUNT (REMINDER_SAMPLE_RATE * (REMINDER_DURATION_MS / 1000u))
#define REMINDER_LOOP_SAMPLES (2u * REMINDER_SAMPLE_RATE)

static inline uint8_t reminder_tone_volume(uint32_t sample)
{
    const uint32_t steps = sample / (2u * REMINDER_LOOP_SAMPLES);
    return steps >= 10 ? 100 : 90 + steps;
}

static inline bool reminder_tone_timed_out(uint32_t now, uint32_t started, uint32_t duration_ticks)
{
    // The signed comparison tolerates a tick wrap and a sample taken just before startup.
    return (int32_t)(now - started) >= (int32_t)duration_ticks;
}

static inline int16_t reminder_tone_sample(uint32_t sample)
{
    static const int16_t sine[] = {
        0, 1171, 2296, 3333, 4243, 4989, 5543, 5885, 6000, 5885, 5543, 4989, 4243, 3333, 2296, 1171,
        0, -1171, -2296, -3333, -4243, -4989, -5543, -5885, -6000, -5885, -5543, -4989, -4243, -3333, -2296, -1171,
    };
    static const struct { uint16_t start, duration, hz; } notes[] = {
        {0, 2880, 523}, {3360, 2880, 659}, {6720, 6400, 784},
    };
    if (sample >= REMINDER_SAMPLE_COUNT) return 0;
    const uint32_t beat = sample % REMINDER_LOOP_SAMPLES;
    for (unsigned i = 0; i < sizeof(notes) / sizeof(notes[0]); i++) {
        const uint32_t age = beat - notes[i].start;
        if (age >= notes[i].duration) continue;
        const uint32_t phase = age * notes[i].hz * 32u;
        const uint32_t step = phase / REMINDER_SAMPLE_RATE;
        const uint32_t fraction = phase % REMINDER_SAMPLE_RATE;
        const int32_t wave = sine[step % 32] +
            (sine[(step + 1) % 32] - sine[step % 32]) * (int32_t)fraction / (int32_t)REMINDER_SAMPLE_RATE;
        // A short attack prevents clicks. The falling envelope softens each note.
        const int32_t envelope = age < 128 ? (int32_t)age * notes[i].duration / 128 :
                                           (int32_t)(notes[i].duration - age);
        return (int16_t)(wave * envelope / notes[i].duration);
    }
    return 0;
}
