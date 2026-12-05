#include "thought_store.h"

#include <string.h>

#include "esp_partition.h"
#include "esp_random.h"

#define SLOT_SIZE 0x40000u
#define SLOT_COUNT 8
#define DATA_OFFSET 0x1000u
#define MAX_RECORDING 240000u
#define RECORD_MAGIC 0x54484731u

typedef struct {
    uint32_t magic;
    uint32_t size;
    uint64_t id;
    uint32_t order;
    uint32_t reserved;
} record_t;

static const esp_partition_t *storage;
static record_t records[SLOT_COUNT];
static unsigned cursor;
static uint32_t latest;
static int writer = -1;
static size_t written;
static int prepared = -1;
static size_t erased;

static bool valid(record_t record)
{
    return record.magic == RECORD_MAGIC && record.size > 0 && record.size <= MAX_RECORDING && record.id != 0;
}

bool thought_store_init(void)
{
    cursor = latest = 0;
    thought_store_abort();
    prepared = -1;
    erased = 0;
    storage = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_ANY, "thoughts");
    if (!storage || storage->size != SLOT_COUNT * SLOT_SIZE) { storage = NULL; return false; }
    for (unsigned slot = 0; slot < SLOT_COUNT; slot++) {
        if (esp_partition_read(storage, slot * SLOT_SIZE, &records[slot], sizeof(record_t)) != ESP_OK) {
            storage = NULL;
            return false;
        }
        if (valid(records[slot]) && records[slot].order >= latest) {
            latest = records[slot].order;
            cursor = (slot + 1) % SLOT_COUNT;
        }
    }
    return true;
}

static int free_slot(void)
{
    for (unsigned i = 0; i < SLOT_COUNT; i++) {
        unsigned slot = (cursor + i) % SLOT_COUNT;
        if (!valid(records[slot])) return slot;
    }
    return -1;
}

void thought_store_prepare_step(void)
{
    if (!storage || writer >= 0) return;
    if (prepared < 0) { prepared = free_slot(); erased = 0; }
    if (prepared < 0 || erased == SLOT_SIZE) return;
    if (esp_partition_erase_range(storage, prepared * SLOT_SIZE + erased, DATA_OFFSET) == ESP_OK)
        erased += DATA_OFFSET;
}

bool thought_store_begin(void)
{
    if (!storage || writer >= 0) return false;
    const int slot = prepared >= 0 ? prepared : free_slot();
    if (slot < 0) return false;
    const size_t done = prepared == slot ? erased : 0;
    if (done < SLOT_SIZE && esp_partition_erase_range(storage, slot * SLOT_SIZE + done, SLOT_SIZE - done) != ESP_OK)
        return false;
    writer = slot;
    written = 0;
    cursor = (slot + 1) % SLOT_COUNT;
    prepared = -1;
    erased = 0;
    return true;
}

bool thought_store_append(const void *data, size_t size)
{
    if (writer < 0 || size > MAX_RECORDING - written) return false;
    if (esp_partition_write(storage, writer * SLOT_SIZE + DATA_OFFSET + written, data, size) != ESP_OK) return false;
    written += size;
    return true;
}

bool thought_store_finish(void)
{
    if (writer < 0 || !written) { thought_store_abort(); return false; }
    record_t record = {.magic = RECORD_MAGIC, .size = written, .order = ++latest};
    do { esp_fill_random(&record.id, sizeof(record.id)); } while (!record.id);
    // Publish only after the payload and metadata have been written completely.
    const size_t offset = writer * SLOT_SIZE;
    const uint32_t staging_magic = record.magic;
    record.magic = UINT32_MAX;
    bool saved = esp_partition_write(storage, offset, &record, sizeof(record)) == ESP_OK &&
                 esp_partition_write(storage, offset, &staging_magic, sizeof(staging_magic)) == ESP_OK;
    record.magic = staging_magic;
    if (saved) records[writer] = record;
    thought_store_abort();
    return saved;
}

void thought_store_abort(void)
{
    writer = -1;
    written = 0;
}

int thought_store_oldest(uint64_t *id, size_t *size)
{
    int first = -1;
    for (unsigned slot = 0; slot < SLOT_COUNT; slot++) {
        if (valid(records[slot]) && (first < 0 || records[slot].order < records[first].order)) first = slot;
    }
    if (first >= 0) {
        *id = records[first].id;
        *size = records[first].size;
    }
    return first;
}

bool thought_store_read(int slot, size_t offset, void *data, size_t size)
{
    return slot >= 0 && slot < SLOT_COUNT && valid(records[slot]) &&
           offset <= records[slot].size && size <= records[slot].size - offset &&
           esp_partition_read(storage, slot * SLOT_SIZE + DATA_OFFSET + offset, data, size) == ESP_OK;
}

bool thought_store_ack(int slot, uint64_t id)
{
    if (slot < 0 || slot >= SLOT_COUNT || !valid(records[slot]) || records[slot].id != id) return false;
    const uint32_t tombstone = 0;
    if (esp_partition_write(storage, slot * SLOT_SIZE, &tombstone, sizeof(tombstone)) != ESP_OK) return false;
    memset(&records[slot], 0, sizeof(record_t));
    return true;
}
