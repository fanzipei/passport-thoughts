#pragma once

#include <stdbool.h>

// Android StudyPages measures one line at the active font and sends 1.2 times
// that height. Keeping the marker calculation independent makes it host-testable.
#define CHECKLIST_ROW_TOP 36
#define CHECKLIST_DEFAULT_ROW_STEP 0
#define CHECKLIST_BOX_HEIGHT 13
#define CHECKLIST_LEGACY_TOP 11
#define CHECKLIST_LEGACY_STEP 27
#define CHECKLIST_LEGACY_ENHANCED_TOP 56
#define CHECKLIST_LEGACY_ENHANCED_STEP 46

static inline int checklist_marker_top(bool enhanced, int row, int row_step)
{
    if (!enhanced) return CHECKLIST_LEGACY_TOP + row * CHECKLIST_LEGACY_STEP;
    if (row_step <= 0) return CHECKLIST_LEGACY_ENHANCED_TOP + row * CHECKLIST_LEGACY_ENHANCED_STEP;
    return CHECKLIST_ROW_TOP + row * row_step + (row_step - CHECKLIST_BOX_HEIGHT) / 2;
}

// Continuation rows belong to the preceding visible item. A page may begin with
// continuations; those rows then form one selectable group starting at row zero.
static inline int checklist_next_item(int current, int count, unsigned continued)
{
    int next = current + 1;
    while (next < count && (continued & (1u << next))) next++;
    return next < count ? next : current;
}

static inline int checklist_previous_item(int current, unsigned continued)
{
    if (current <= 0) return current;
    int previous = current - 1;
    while (previous > 0 && (continued & (1u << previous))) previous--;
    return previous;
}

static inline bool checklist_same_item(int row, int selected, unsigned continued)
{
    while (row > 0 && (continued & (1u << row))) row--;
    return row == selected;
}
