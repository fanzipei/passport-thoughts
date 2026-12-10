#pragma once

typedef enum {
    NATIVE_TEXT_PLAIN,
    NATIVE_TEXT_TODO,
    NATIVE_TEXT_DONE,
    NATIVE_TEXT_CONTINUED,
} native_text_line_kind_t;

static inline native_text_line_kind_t native_text_line_kind(const char *line)
{
    if (line[0] == ' ' && line[1] == ' ') return NATIVE_TEXT_CONTINUED;
    const unsigned char *p = (const unsigned char *)line;
    if (p[0] == 0xe2 && p[1] == 0x96 && (p[2] == 0xa0 || p[2] == 0xa1) && p[3] == ' ')
        return p[2] == 0xa1 ? NATIVE_TEXT_TODO : NATIVE_TEXT_DONE;
    return NATIVE_TEXT_PLAIN;
}

static inline const char *native_text_item_body(const char *line, native_text_line_kind_t kind)
{
    if (kind == NATIVE_TEXT_CONTINUED) return line + 2;
    if (kind == NATIVE_TEXT_TODO || kind == NATIVE_TEXT_DONE) return line + 4;
    return line;
}

// The generated font supplies the base height. Add 20%, rounded to the nearest pixel.
static inline int native_text_line_space(int font_line_height)
{
    return font_line_height > 0 ? (font_line_height + 4) / 5 : 0;
}

static inline int native_text_scroll_offset(int current, int delta, int content_height, int viewport_height)
{
    if (content_height <= viewport_height) return 0;
    const int minimum = viewport_height - content_height;
    int next = current + delta;
    if (next < minimum) next = minimum;
    if (next > 0) next = 0;
    return next;
}
