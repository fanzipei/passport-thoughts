#pragma once

#include <stddef.h>
#include <stdbool.h>
#include <stdint.h>
#include <string.h>

// Read MSB-first monochrome pixels from a clipped source row. White and black
// have identical representations before and after the panel's RGB565 byte swap.
static inline void voice_blit_mono_row(uint16_t *target, const uint8_t *source,
                                       unsigned first_column, size_t width)
{
    for (size_t i = 0; i < width; ++i) {
        unsigned column = first_column + i;
        target[i] = (source[column / 8] & (0x80u >> (column % 8))) ? UINT16_MAX : 0;
    }
}

static inline uint8_t voice_gray_pixel(const uint8_t *row, unsigned x)
{
    return (row[x / 4] >> (6u - 2u * (x % 4))) & 3u;
}

static inline void voice_blit_gray_row(uint16_t *target, const uint8_t *source,
                                      unsigned first_column, size_t width)
{
    static const uint16_t gray[] = {0x0000, 0x52aa, 0xad55, 0xffff};
    for (size_t x = 0; x < width; x++) target[x] = gray[voice_gray_pixel(source, first_column + x)];
}

// Read the small monochrome image in place, moving upward so source rows are not overwritten.
static inline unsigned voice_compact_pixel(const uint8_t *row, unsigned x, bool grayscale)
{
    if (grayscale) return voice_gray_pixel(row, x);
    return (row[x / 8] & (0x80u >> (x % 8))) ? 3 : 0;
}

static inline void voice_expand_compact_gray(uint8_t *image, unsigned width, unsigned height,
                                             unsigned source_width, unsigned source_height, bool grayscale)
{
    const unsigned stride = source_width / (grayscale ? 4 : 8);
    uint8_t source_rows[2][stride];
    for (unsigned y = height; y-- > 0;) {
        const unsigned sy = y * source_height / height;
        const unsigned next_y = sy + (sy + 1 < source_height);
        const unsigned fy = y * source_height % height;
        uint8_t *upper = source_rows[0], *lower = source_rows[1];
        memcpy(upper, image + sy * stride, stride);
        memcpy(lower, image + next_y * stride, stride);
        uint8_t *row = image + y * (width / 4);
        memset(row, 0, width / 4);
        for (unsigned x = 0; x < width; x++) {
            const unsigned sx = x * source_width / width;
            const unsigned next_x = sx + (sx + 1 < source_width);
            const unsigned fx = x * source_width % width;
            const unsigned shade = voice_compact_pixel(upper, sx, grayscale) * (width - fx) * (height - fy) +
                                   voice_compact_pixel(upper, next_x, grayscale) * fx * (height - fy) +
                                   voice_compact_pixel(lower, sx, grayscale) * (width - fx) * fy +
                                   voice_compact_pixel(lower, next_x, grayscale) * fx * fy;
            row[x / 4] |= ((shade + width * height / 2) / (width * height)) << (6 - 2 * (x % 4));
        }
    }
}

typedef struct {
    size_t written;
    unsigned pending;
    bool repeat;
} voice_page_decoder_t;

// Each token is either 1–128 literal bytes or 3–130 copies of the next byte.
// Keep token state across BLE writes because an ATT packet can split a token.
static inline bool voice_page_decode(voice_page_decoder_t *state, uint8_t *target, size_t capacity,
                                     const uint8_t *source, size_t length)
{
    while (length) {
        if (!state->pending) {
            const unsigned control = *source++;
            length--;
            state->repeat = (control & 0x80u) != 0;
            state->pending = (control & 0x7fu) + (state->repeat ? 3 : 1);
            if (state->pending > capacity - state->written) return false;
        } else if (state->repeat) {
            memset(target + state->written, *source++, state->pending);
            length--;
            state->written += state->pending;
            state->pending = 0;
        } else {
            const size_t take = length < state->pending ? length : state->pending;
            memcpy(target + state->written, source, take);
            source += take;
            length -= take;
            state->pending -= take;
            state->written += take;
        }
    }
    return true;
}
