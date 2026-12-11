#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "thought_backup.h"

#define THOUGHT_OFFLINE_LIMIT 64
#define THOUGHT_OFFLINE_WIRE_BYTES 15
#define THOUGHT_OFFLINE_BLOB_MAX (10 + THOUGHT_OFFLINE_LIMIT * 16)
#define THOUGHT_OFFLINE_PIN 4
#define THOUGHT_OFFLINE_UNPIN 5

typedef struct {
    uint8_t digest[8];
    uint8_t note, item, operation, reserved;
    uint32_t id;
} thought_offline_op_t;

void thought_offline_reset(void);
bool thought_offline_decode(const void *data, size_t size);
size_t thought_offline_encode(void *data, size_t capacity);
unsigned thought_offline_count(void);
bool thought_offline_peek(thought_offline_op_t *operation);
bool thought_offline_append(unsigned note, unsigned item, unsigned operation, const uint8_t digest[8]);
bool thought_offline_acknowledge(uint32_t id);
bool thought_offline_pinned(const uint8_t digest[8], unsigned note, bool original);

// Apply operations without changing original item indexes. source_items maps
// each visible marker/continuation row back to the snapshot's original item.
unsigned thought_offline_apply(char *text, const uint8_t digest[8], unsigned note,
                               uint8_t source_items[THOUGHT_CHECKLIST_LIMIT]);
