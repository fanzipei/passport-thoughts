#include <assert.h>
#include <stdint.h>
#include <string.h>

#include "voice_pixels.h"

int main(void)
{
    const uint8_t source[] = {0xa5, 0x80};
    uint16_t target[] = {123, 123, 123, 123, 123, 123, 123, 123};
    voice_blit_mono_row(&target[1], source, 3, 6);
    // A partial display refresh can start at a sub-byte pixel and cross into
    // the next byte. The adjacent pixels in the flush buffer must survive.
    assert(target[0] == 123 && target[7] == 123);
    assert(target[1] == 0 && target[2] == 0 && target[3] == UINT16_MAX);
    assert(target[4] == 0 && target[5] == UINT16_MAX && target[6] == UINT16_MAX);

    const uint8_t gray[] = {0x1b, 0xe4};
    voice_blit_gray_row(&target[1], gray, 2, 4);
    assert(target[0] == 123 && target[5] == UINT16_MAX);
    assert(target[1] == 0xad55 && target[2] == UINT16_MAX && target[3] == UINT16_MAX && target[4] == 0xad55);

    uint8_t compact[16] = {0x80, 0x00};
    voice_expand_compact_gray(compact, 16, 4, 8, 2, false);
    assert(voice_gray_pixel(compact, 0) == 3 && voice_gray_pixel(compact, 1) == 2);
    assert(voice_gray_pixel(compact + 4, 0) == 2 && voice_gray_pixel(compact + 4, 1) == 1);
    assert(voice_gray_pixel(compact + 8, 0) == 0 && voice_gray_pixel(compact + 12, 0) == 0);
    uint8_t compact_gray[16] = {0x6c, 0xff, 0x00, 0xff};
    voice_expand_compact_gray(compact_gray, 16, 4, 8, 2, true);
    assert(voice_gray_pixel(compact_gray, 0) == 1);
    assert(voice_gray_pixel(compact_gray, 2) == 2);
    assert(voice_gray_pixel(compact_gray + 8, 14) == 3);

    uint8_t unpacked[8] = {0};
    const uint8_t frame[] = {1, 0x11, 0x22, 0x83, 0xff};
    const uint8_t expected[] = {0x11, 0x22, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff};
    voice_page_decoder_t decoder = {0};
    // Every byte boundary is a legal BLE fragment boundary.
    for (size_t i = 0; i < sizeof(frame); ++i)
        assert(voice_page_decode(&decoder, unpacked, sizeof(unpacked), &frame[i], 1));
    assert(decoder.written == sizeof(expected) && decoder.pending == 0);
    assert(memcmp(unpacked, expected, sizeof(expected)) == 0);
    assert(!voice_page_decode(&decoder, unpacked, sizeof(unpacked), frame, 1));
}
