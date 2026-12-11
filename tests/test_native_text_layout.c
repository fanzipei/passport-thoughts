#include "native_text_layout.h"
#include <assert.h>
#include <stdio.h>

int main(void)
{
    assert(native_text_line_kind("ordinary") == NATIVE_TEXT_PLAIN);
    assert(native_text_line_kind("\xe2\x96\xa1 task") == NATIVE_TEXT_TODO);
    assert(native_text_line_kind("\xe2\x96\xa0 done") == NATIVE_TEXT_DONE);
    assert(native_text_line_kind("  continued") == NATIVE_TEXT_CONTINUED);
    assert(native_text_item_body("  continued", NATIVE_TEXT_CONTINUED)[0] == 'c');
    assert(native_text_item_body("\xe2\x96\xa1 task", NATIVE_TEXT_TODO)[0] == 't');
    assert(native_text_line_space(25) == 5);
    assert(native_text_line_space(20) == 4);
    assert(native_text_title_y(58) == 63);
    assert(native_text_viewport_y(34, 0) == 44);
    assert(native_text_viewport_y(34, 1) == 68);
    assert(native_text_viewport_height(264, 0) == 244);
    assert(native_text_viewport_height(264, 1) == 226);
    assert(native_text_title_y(34) == 39);
    assert(native_text_title_y(34) + NATIVE_TEXT_TITLE_HEIGHT == native_text_viewport_y(34, 1));
    assert(native_text_scroll_offset(0, -194, 354, 194) == -160);
    assert(native_text_scroll_offset(-160, 0, 354, 194) == -160);
    assert(native_text_scroll_offset(0, -162, 354, 192) == -162);
    assert(native_text_scroll_offset(-100, -162, 354, 192) == -162);
    assert(native_text_scroll_offset(-162, 162, 354, 192) == 0);
    assert(native_text_scroll_offset(-50, 0, 100, 192) == 0);
    puts("Native thought text layout: PASS");
    return 0;
}
