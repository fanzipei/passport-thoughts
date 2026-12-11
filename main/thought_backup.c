#include "thought_backup.h"
#include "esp_partition.h"
#include <string.h>

#define SECTOR 4096u
#define STRIDE (THOUGHT_BACKUP_ITEM_MAX + 2u)
#define MAGIC 0x314b4254u

typedef struct {
    uint32_t magic, generation, count;
    uint8_t digest[8];
} header_t;

static const esp_partition_t *storage;
static size_t bank_size;
static header_t active, incoming;
static int bank = -1;
static bool writing;
static unsigned item;
static size_t written, erased;

bool thought_backup_init(void)
{
    bank = -1;
    writing = false;
    storage = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_ANY, "thought_text");
    if (!storage || storage->size % (2 * SECTOR) || storage->size / 2 < SECTOR + THOUGHT_BACKUP_LIMIT * STRIDE) {
        storage = NULL;
        return false;
    }
    bank_size = storage->size / 2;
    for (int i = 0; i < 2; i++) {
        header_t h;
        if (esp_partition_read(storage, i * bank_size, &h, sizeof(h)) != ESP_OK) continue;
        if (h.magic == MAGIC && h.count <= THOUGHT_BACKUP_LIMIT &&
            (bank < 0 || (int32_t)(h.generation - active.generation) > 0)) {
            bank = i;
            active = h;
        }
    }
    return true;
}

unsigned thought_backup_count(void) { return bank < 0 ? 0 : active.count; }
bool thought_backup_has_snapshot(void) { return bank >= 0; }

bool thought_backup_matches(unsigned count, const uint8_t digest[8])
{
    return bank >= 0 && active.count == count && memcmp(active.digest, digest, 8) == 0;
}

bool thought_backup_digest(uint8_t digest[8])
{
    if (bank < 0 || !digest) return false;
    memcpy(digest, active.digest, 8);
    return true;
}

static int staging(void) { return bank == 0 ? 1 : 0; }
static size_t slot(unsigned index) { return SECTOR + index * STRIDE; }

bool thought_backup_begin(unsigned count, const uint8_t digest[8])
{
    writing = false;
    if (!storage || count > THOUGHT_BACKUP_LIMIT ||
        esp_partition_erase_range(storage, staging() * bank_size, SECTOR) != ESP_OK) return false;
    incoming = (header_t){.magic = UINT32_MAX, .generation = bank < 0 ? 1 : active.generation + 1, .count = count};
    memcpy(incoming.digest, digest, 8);
    item = 0;
    written = 0;
    erased = SECTOR;
    return writing = true;
}

bool thought_backup_append(size_t offset, const uint8_t *data, size_t size)
{
    if (!writing || item >= incoming.count || offset != written || !size || size > THOUGHT_BACKUP_ITEM_MAX - written)
        return false;
    const size_t base = staging() * bank_size;
    const size_t start = slot(item) + 2 + written;
    while (erased < start + size) {
        if (esp_partition_erase_range(storage, base + erased, SECTOR) != ESP_OK) return false;
        erased += SECTOR;
    }
    if (esp_partition_write(storage, base + start, data, size) != ESP_OK) return false;
    written += size;
    return true;
}

bool thought_backup_finish_item(size_t expected)
{
    if (!writing || item >= incoming.count || written <= THOUGHT_BACKUP_ITEM_HEADER || written != expected) return false;
    const size_t offset = staging() * bank_size + slot(item);
    uint8_t header[4];
    if (esp_partition_read(storage, offset + 2, header, sizeof(header)) != ESP_OK) return false;
    const size_t text_size = header[2] | (unsigned)header[3] << 8;
    const size_t start = THOUGHT_BACKUP_ITEM_HEADER + text_size;
    const uint8_t format = header[1] & 7;
    if ((header[0] & 3) < 1 || (header[0] & 3) > 2 || ((header[0] & 0x7f) >> 2) > THOUGHT_CHECKLIST_LIMIT ||
        format < 1 || format > 6 || text_size > THOUGHT_BACKUP_ITEM_MAX - THOUGHT_BACKUP_ITEM_HEADER ||
        (format != 6 && text_size > 448) || (format == 6 ? start != written : start >= written) ||
        (format == 2 && written - start != THOUGHT_BACKUP_COMPACT_BYTES)) return false;
    uint16_t len = written;
    if (esp_partition_write(storage, offset, &len, sizeof(len)) != ESP_OK) return false;
    item++;
    written = 0;
    return true;
}

bool thought_backup_commit(void)
{
    if (!writing || item != incoming.count) return false;
    const int next = staging();
    const size_t offset = next * bank_size;
    const uint32_t magic = MAGIC;
    writing = false;
    if (esp_partition_write(storage, offset, &incoming, sizeof(incoming)) != ESP_OK ||
        esp_partition_write(storage, offset, &magic, sizeof(magic)) != ESP_OK) return false;
    bank = next;
    active = incoming;
    return true;
}

void thought_backup_abort(void) { writing = false; }

size_t thought_backup_item_size(unsigned index)
{
    uint16_t len;
    if (index >= thought_backup_count() ||
        esp_partition_read(storage, bank * bank_size + slot(index), &len, sizeof(len)) != ESP_OK ||
        len <= THOUGHT_BACKUP_ITEM_HEADER || len > THOUGHT_BACKUP_ITEM_MAX) return 0;
    return len;
}

bool thought_backup_read(unsigned index, size_t offset, void *data, size_t size)
{
    const size_t len = thought_backup_item_size(index);
    return len && offset <= len && size <= len - offset &&
           esp_partition_read(storage, bank * bank_size + slot(index) + 2 + offset, data, size) == ESP_OK;
}
