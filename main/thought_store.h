#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

bool thought_store_init(void);
void thought_store_prepare_step(void);
bool thought_store_begin(void);
bool thought_store_append(const void *data, size_t size);
bool thought_store_finish(void);
void thought_store_abort(void);
int thought_store_oldest(uint64_t *id, size_t *size);
bool thought_store_read(int slot, size_t offset, void *data, size_t size);
bool thought_store_ack(int slot, uint64_t id);
