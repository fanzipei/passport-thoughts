#include "esp_partition.h"
#include "esp_random.h"
#include "thought_store.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>

static uint8_t flash[0x200000];
static const esp_partition_t partition = {.size = sizeof(flash)};
static bool exists = true;
static unsigned erases;

const esp_partition_t *esp_partition_find_first(int type, int subtype, const char *label)
{
    assert(type == ESP_PARTITION_TYPE_DATA && subtype == ESP_PARTITION_SUBTYPE_ANY && !strcmp(label, "thoughts"));
    return exists ? &partition : NULL;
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
    const uint8_t *bytes = data;
    for (size_t i = 0; i < len; i++) flash[offset + i] &= bytes[i];
    return ESP_OK;
}

int esp_partition_erase_range(const esp_partition_t *p, size_t offset, size_t len)
{
    assert(p == &partition && offset + len <= sizeof(flash));
    memset(flash + offset, 0xff, len);
    erases++;
    return ESP_OK;
}

void esp_fill_random(void *buffer, size_t length)
{
    static uint64_t value;
    assert(length == sizeof(value));
    value++;
    memcpy(buffer, &value, length);
}

int main(void)
{
    memset(flash, 0xff, sizeof(flash));
    exists = false;
    assert(!thought_store_init() && !thought_store_begin());
    exists = true;
    assert(thought_store_init());
    const uint8_t audio[] = {1, 8, 9};
    assert(thought_store_begin() && thought_store_append(audio, sizeof(audio)));
    // A reset before the commit marker must not make a partial recording visible.
    uint64_t id;
    size_t size;
    assert(thought_store_init() && thought_store_oldest(&id, &size) == -1);
    for (int i = 0; i < 8; i++) {
        assert(thought_store_begin());
        assert(thought_store_append(audio, sizeof(audio)));
        assert(thought_store_finish());
    }
    assert(!thought_store_begin());
    assert(thought_store_init());
    for (uint64_t n = 1; n <= 8; n++) {
        int slot = thought_store_oldest(&id, &size);
        uint8_t copy[sizeof(audio)];
        assert(slot >= 0 && id == n && size == sizeof(audio));
        assert(thought_store_read(slot, 0, copy, size) && !memcmp(copy, audio, size));
        assert(!thought_store_ack(slot, id + 1));
        assert(thought_store_oldest(&id, &size) == slot && id == n);
        assert(thought_store_ack(slot, id));
        assert(thought_store_init());
    }
    assert(thought_store_oldest(&id, &size) == -1);
    for (int i = 0; i < 64; i++) thought_store_prepare_step();
    unsigned remaining_erases = erases;
    thought_store_prepare_step();
    assert(thought_store_begin() && erases == remaining_erases);
    puts("Offline recordings: reboot, FIFO, queue full, and matched acknowledgment PASS");
}
