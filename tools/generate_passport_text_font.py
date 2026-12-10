#!/usr/bin/env python3
"""Generate self-verified LVGL 9 thought fonts with full legacy CJK coverage.

The primary font uses 2 bpp for ASCII and GB2312 level-1 Han characters.
The fallback retains every other legacy code point, including symbols, at 1 bpp. No lv_font_conv or
Node.js runtime is involved. The source font is not copied.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
from pathlib import Path
import re

from fontTools.ttLib import TTFont
from PIL import Image, ImageDraw, ImageFont


@dataclass
class Glyph:
    codepoint: int
    advance: int
    x: int
    y: int
    pixels: tuple[int, ...]
    width: int
    height: int
    packed: bytes = b""


def legacy_codepoints() -> set[int]:
    result = set(range(0x20, 0x7F))
    for start, end in (
        (0x3000, 0x3029), (0x302E, 0x3030), (0x3033, 0x303F),
        (0x4E00, 0x9FFF), (0xFF00, 0xFFEF), (0x25A0, 0x25CF),
    ):
        result.update(range(start, end + 1))
    return result


def gb2312_level_one() -> set[int]:
    result = set()
    for high in range(0xB0, 0xD8):
        for low in range(0xA1, 0xFF):
            try:
                result.add(ord(bytes((high, low)).decode("gb2312")))
            except UnicodeDecodeError:
                pass
    assert len(result) == 3755
    return result


def rasterize(font: ImageFont.FreeTypeFont, codepoint: int) -> Glyph:
    char = chr(codepoint)
    ascent, _ = font.getmetrics()
    bbox = font.getbbox(char)
    image = Image.new("L", (bbox[2] - bbox[0], bbox[3] - bbox[1]))
    ImageDraw.Draw(image).text((-bbox[0], -bbox[1]), char, font=font, fill=255)
    ink = image.getbbox()
    advance = round(font.getlength(char) * 16)
    if ink is None:
        return Glyph(codepoint, advance, 0, 0, (), 0, 0)
    left, top, right, bottom = ink
    cropped = image.crop(ink)
    width, height = cropped.size
    # Drawing coordinates begin at getbbox()'s top-left. ofs_y is measured
    # upwards from the baseline, matching LVGL's lv_draw_label.c calculation.
    return Glyph(codepoint, advance, bbox[0] + left, ascent - bbox[1] - bottom,
                 tuple(cropped.tobytes()), width, height)


def pack(glyph: Glyph, bpp: int) -> bytes:
    levels = (1 << bpp) - 1
    values = [(pixel * levels + 127) // 255 for pixel in glyph.pixels]
    output = bytearray()
    for offset in range(0, len(values), 8 // bpp):
        byte = 0
        for value in values[offset:offset + 8 // bpp]:
            byte = (byte << bpp) | value
        byte <<= bpp * (8 // bpp - len(values[offset:offset + 8 // bpp]))
        output.append(byte)
    glyph.packed = bytes(output)
    return glyph.packed


def unpack(data: bytes, width: int, height: int, bpp: int) -> tuple[int, ...]:
    count = width * height
    values = []
    for index in range(count):
        bit = index * bpp
        shift = 8 - bpp - bit % 8
        values.append((data[bit // 8] >> shift) & ((1 << bpp) - 1))
    return tuple(values)


def byte_array(name: str, data: bytes | list[int]) -> str:
    lines = [f"static const uint8_t {name}[] = {{"]
    for offset in range(0, len(data), 12):
        lines.append("    " + ", ".join(f"0x{value:02x}" for value in data[offset:offset + 12]) + ",")
    lines.append("};")
    return "\n".join(lines)


def unicode_array(values: list[int]) -> str:
    lines = ["static const uint16_t unicode_list[] = {"]
    for offset in range(0, len(values), 12):
        lines.append("    " + ", ".join(f"0x{value:x}" for value in values[offset:offset + 12]) + ",")
    lines.append("};")
    return "\n".join(lines)


def emit(name: str, glyphs: list[Glyph], bpp: int, fallback: str, size: int) -> tuple[str, bytes]:
    bitmap = bytearray()
    descriptors = ["    {.bitmap_index = 0, .adv_w = 0, .box_w = 0, .box_h = 0, .ofs_x = 0, .ofs_y = 0},"]
    for glyph in glyphs:
        index = len(bitmap)
        bitmap.extend(pack(glyph, bpp))
        expected = tuple((pixel * ((1 << bpp) - 1) + 127) // 255 for pixel in glyph.pixels)
        assert unpack(glyph.packed, glyph.width, glyph.height, bpp) == expected
        descriptors.append(
            f"    {{.bitmap_index = {index}, .adv_w = {glyph.advance}, .box_w = {glyph.width}, "
            f".box_h = {glyph.height}, .ofs_x = {glyph.x}, .ofs_y = {glyph.y}}}, /* U+{glyph.codepoint:04X} */"
        )
    cmaps = []
    glyph_id_start = 1
    if glyphs and glyphs[0].codepoint == 0x20:
        ascii_count = 0x7F - 0x20
        assert [glyph.codepoint for glyph in glyphs[:ascii_count]] == list(range(0x20, 0x7F))
        cmaps.append(f"""    {{
        .range_start = 0x20, .range_length = {ascii_count}, .glyph_id_start = 1,
        .unicode_list = NULL, .glyph_id_ofs_list = NULL, .list_length = 0,
        .type = LV_FONT_FMT_TXT_CMAP_FORMAT0_TINY
    }},""")
        glyphs_sparse = glyphs[ascii_count:]
        glyph_id_start += ascii_count
    else:
        glyphs_sparse = glyphs
    unicode_list = ""
    if glyphs_sparse:
        start = glyphs_sparse[0].codepoint
        offsets = [glyph.codepoint - start for glyph in glyphs_sparse]
        length = offsets[-1] + 1
        assert length <= 65535 and max(offsets) <= 65535
        unicode_list = unicode_array(offsets) + "\n\n"
        cmaps.append(f"""    {{
        .range_start = 0x{start:x}, .range_length = {length}, .glyph_id_start = {glyph_id_start},
        .unicode_list = unicode_list, .glyph_id_ofs_list = NULL, .list_length = {len(offsets)},
        .type = LV_FONT_FMT_TXT_CMAP_SPARSE_TINY
    }},""")
    guard = name.upper()
    source = f"""/* Generated by tools/generate_passport_text_font.py. Do not edit manually.
 * {size} px, {bpp} bpp, PLAIN bitmaps, {len(glyphs)} code points.
 */
#include \"lvgl.h\"

#ifndef {guard}
#define {guard} 1
#endif
#if {guard}

{byte_array("glyph_bitmap", bitmap)}

static const lv_font_fmt_txt_glyph_dsc_t glyph_dsc[] = {{
{chr(10).join(descriptors)}
}};

{unicode_list}static const lv_font_fmt_txt_cmap_t cmaps[] = {{
{chr(10).join(cmaps)}
}};

static const lv_font_fmt_txt_dsc_t font_dsc = {{
    .glyph_bitmap = glyph_bitmap,
    .glyph_dsc = glyph_dsc,
    .cmaps = cmaps,
    .kern_dsc = NULL,
    .kern_scale = 0,
    .cmap_num = {len(cmaps)},
    .bpp = {bpp},
    .kern_classes = 0,
    .bitmap_format = LV_FONT_FMT_TXT_PLAIN,
}};

extern const lv_font_t {fallback};
const lv_font_t {name} = {{
    .get_glyph_dsc = lv_font_get_glyph_dsc_fmt_txt,
    .get_glyph_bitmap = lv_font_get_bitmap_fmt_txt,
    .line_height = 25,
    .base_line = 6,
    .subpx = LV_FONT_SUBPX_NONE,
    .underline_position = -2,
    .underline_thickness = 1,
    .dsc = &font_dsc,
    .fallback = &{fallback},
    .user_data = NULL,
}};
#endif
"""
    return source, bytes(bitmap)


def verify_emitted(source: str, expected_bitmap: bytes, glyphs: list[Glyph], bpp: int) -> None:
    match = re.search(r"static const uint8_t glyph_bitmap\[\] = \{(.*?)\};", source, re.S)
    assert match
    actual = bytes(int(value, 16) for value in re.findall(r"0x([0-9a-f]{2})", match.group(1)))
    assert actual == expected_bitmap
    for glyph in glyphs:
        expected = tuple((pixel * ((1 << bpp) - 1) + 127) // 255 for pixel in glyph.pixels)
        assert unpack(glyph.packed, glyph.width, glyph.height, bpp) == expected


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--font", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--size", type=int, default=19, help="raster size in pixels (default: 19)")
    args = parser.parse_args()
    if args.size < 8:
        parser.error("--size must be at least 8")
    source_cmap = TTFont(args.font).getBestCmap()
    all_codepoints = sorted(cp for cp in legacy_codepoints() if cp in source_cmap)
    common = gb2312_level_one()
    primary = sorted(cp for cp in all_codepoints if 0x20 <= cp < 0x7F or cp in common)
    fallback = sorted(set(all_codepoints) - set(primary))
    assert set(primary) | set(fallback) == set(all_codepoints)
    assert not set(primary) & set(fallback)

    font = ImageFont.truetype(str(args.font), args.size)
    args.output_dir.mkdir(parents=True, exist_ok=True)
    primary_name = f"passport_text_{args.size}"
    fallback_name = f"passport_text_fallback_{args.size}"
    for name, codepoints, bpp, next_font in (
        (primary_name, primary, 2, fallback_name),
        (fallback_name, fallback, 1, "lv_font_montserrat_20"),
    ):
        glyphs = [rasterize(font, cp) for cp in codepoints]
        source, bitmap = emit(name, glyphs, bpp, next_font, args.size)
        verify_emitted(source, bitmap, glyphs, bpp)
        output = args.output_dir / f"{name}.c"
        output.write_text(source, encoding="utf-8", newline="\n")
        print(f"{output}: {len(glyphs)} glyphs, {bpp} bpp, {len(bitmap)} bitmap bytes")


if __name__ == "__main__":
    main()
