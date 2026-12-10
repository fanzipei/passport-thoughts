#include <assert.h>
#include <stdio.h>
#include "checklist_layout.h"

int main(void)
{
    assert(checklist_marker_top(true, 0, 32) == 45);
    assert(checklist_marker_top(true, 1, 32) == 77);
    assert(checklist_marker_top(true, 5, 32) == 205);
    assert(checklist_marker_top(true, 1, 37) == 85);
    assert(checklist_marker_top(true, 0, 0) == 56);
    assert(checklist_marker_top(true, 1, 0) == 102);
    assert(checklist_marker_top(false, 0, 32) == 11);
    assert(checklist_marker_top(false, 3, 32) == 92);
    assert(CHECKLIST_ROW_TOP + 6 * 32 == 228);
    assert(232 - (CHECKLIST_ROW_TOP + 6 * 32) == 4);
    const unsigned continued = (1u << 1) | (1u << 2) | (1u << 5);
    assert(checklist_next_item(0, 6, continued) == 3);
    assert(checklist_next_item(3, 6, continued) == 4);
    assert(checklist_next_item(4, 6, continued) == 4);
    assert(checklist_previous_item(3, continued) == 0);
    assert(checklist_previous_item(4, continued) == 3);
    assert(checklist_previous_item(0, continued) == 0);
    assert(checklist_same_item(2, 0, continued));
    assert(!checklist_same_item(3, 0, continued));
    assert(checklist_next_item(0, 3, 3) == 2);
    assert(checklist_previous_item(2, 3) == 0);
    puts("Checklist row layout and item-based selection: PASS");
    return 0;
}
