#include "esp_partition.h"
#include "thought_backup.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>

static uint8_t flash[0x106000];
static const esp_partition_t partition = {.size = sizeof(flash)};
static bool fail_publish;

const esp_partition_t *esp_partition_find_first(int type, int subtype, const char *label)
{
    assert(type == ESP_PARTITION_TYPE_DATA && subtype == ESP_PARTITION_SUBTYPE_ANY && !strcmp(label, "thought_text"));
    return &partition;
}

int esp_partition_read(const esp_partition_t *p, size_t offset, void *data, size_t len)
{
    assert(p == &partition && offset + len <= sizeof(flash));
    memcpy(data, flash + offset, len);
    return ESP_OK;
}

int esp_partition_write(const esp_partition_t *p, size_t offset, const void *data, size_t len)
{
    assert(p == &partition && offset + len <= sizeof(flash));
    if (fail_publish && offset % (sizeof(flash) / 2) == 0 && len == 4) return -1;
    const uint8_t *bytes = data;
    for (size_t i = 0; i < len; i++) flash[offset + i] &= bytes[i];
    return ESP_OK;
}

int esp_partition_erase_range(const esp_partition_t *p, size_t offset, size_t len)
{
    assert(p == &partition && offset % 4096 == 0 && len == 4096 && offset + len <= sizeof(flash));
    memset(flash + offset, 0xff, len);
    return ESP_OK;
}

int main(void)
{
    // Format 2 with an encoded 36 px checklist row pitch in the upper five bits.
    static uint8_t item[THOUGHT_BACKUP_ITEM_HEADER + 448 + THOUGHT_BACKUP_COMPACT_BYTES] =
        {2, 2 | (16 << 3), 192, 1, 120, 86, 52, 18};
    const uint8_t first[8] = {1}, next[8] = {2};
    memset(flash, 0xff, sizeof(flash));
    assert(thought_backup_init() && !thought_backup_has_snapshot() && !thought_backup_count());
    assert(thought_backup_begin(THOUGHT_BACKUP_LIMIT, first));
    for (unsigned i = 0; i < THOUGHT_BACKUP_LIMIT; i++) {
        item[16] = i;
        assert(!thought_backup_append(1, item, 1));
        assert(thought_backup_append(0, item, 1900));
        assert(!thought_backup_finish_item(sizeof(item)));
        assert(thought_backup_append(1900, item + 1900, sizeof(item) - 1900));
        assert(thought_backup_finish_item(sizeof(item)));
    }
    assert(thought_backup_commit());
    assert(thought_backup_init() && thought_backup_matches(250, first));
    uint8_t last;
    assert(thought_backup_read(249, 16, &last, 1) && last == 249);
    uint32_t alarm;
    assert(thought_backup_read(249, 4, &alarm, sizeof(alarm)) && alarm == 0x12345678);
    assert(!thought_backup_read(250, 0, &last, 1));
    assert(thought_backup_begin(1, next) && thought_backup_append(0, item, sizeof(item)));
    assert(!thought_backup_commit());
    assert(thought_backup_init() && thought_backup_matches(250, first));
    uint8_t native[THOUGHT_BACKUP_ITEM_HEADER + 600] = {1, 6, 88, 2};
    memset(native + THOUGHT_BACKUP_ITEM_HEADER, 'x', 600);
    assert(thought_backup_begin(1, next) && thought_backup_append(0, native, sizeof(native)));
    assert(thought_backup_finish_item(sizeof(native)) && thought_backup_commit());
    assert(thought_backup_init() && thought_backup_matches(1, next));
    assert(thought_backup_begin(1, next) && thought_backup_append(0, native, sizeof(native)));
    assert(!thought_backup_finish_item(sizeof(native) - 1));
    thought_backup_abort();
    assert(thought_backup_begin(0, next));
    fail_publish = true;
    assert(!thought_backup_commit());
    assert(thought_backup_init() && thought_backup_matches(1, next));
    fail_publish = false;
    assert(thought_backup_begin(0, next) && thought_backup_commit());
    assert(thought_backup_init() && thought_backup_has_snapshot() && thought_backup_matches(0, next));
    puts("Offline backup: full capacity, restart, interrupted update, and empty snapshot PASS");
}
