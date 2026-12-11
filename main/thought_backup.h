#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define THOUGHT_BACKUP_LIMIT 250
#define THOUGHT_BACKUP_ITEM_MAX 2126
#define THOUGHT_BACKUP_ITEM_HEADER 16
#define THOUGHT_BACKUP_ALARMS 3
#define THOUGHT_BACKUP_COMPACT_W 112
#define THOUGHT_BACKUP_COMPACT_H 116
#define THOUGHT_BACKUP_COMPACT_STRIDE (THOUGHT_BACKUP_COMPACT_W / 8)
#define THOUGHT_BACKUP_COMPACT_BYTES (THOUGHT_BACKUP_COMPACT_STRIDE * THOUGHT_BACKUP_COMPACT_H)
#define THOUGHT_CHECKLIST_LIMIT 8

bool thought_backup_init(void);
bool thought_backup_has_snapshot(void);
unsigned thought_backup_count(void);
bool thought_backup_matches(unsigned count, const uint8_t digest[8]);
bool thought_backup_digest(uint8_t digest[8]);
bool thought_backup_begin(unsigned count, const uint8_t digest[8]);
bool thought_backup_append(size_t offset, const uint8_t *data, size_t size);
bool thought_backup_finish_item(size_t expected);
bool thought_backup_commit(void);
void thought_backup_abort(void);
size_t thought_backup_item_size(unsigned index);
bool thought_backup_read(unsigned index, size_t offset, void *data, size_t size);
