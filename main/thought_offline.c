#include "thought_offline.h"
#include "native_text_layout.h"

#include <string.h>

#define QUEUE_MAGIC 0x314f5054u

static thought_offline_op_t operations[THOUGHT_OFFLINE_LIMIT];
static unsigned count;
static uint32_t next_id = 1;

static void put16(uint8_t *out, uint16_t value)
{
    out[0] = value;
    out[1] = value >> 8;
}

static void put32(uint8_t *out, uint32_t value)
{
    for (unsigned i = 0; i < 4; i++) out[i] = value >> (8 * i);
}

static uint16_t get16(const uint8_t *in) { return in[0] | (uint16_t)in[1] << 8; }
static uint32_t get32(const uint8_t *in)
{
    return in[0] | (uint32_t)in[1] << 8 | (uint32_t)in[2] << 16 | (uint32_t)in[3] << 24;
}

void thought_offline_reset(void)
{
    count = 0;
    next_id = 1;
    memset(operations, 0, sizeof(operations));
}

unsigned thought_offline_count(void) { return count; }

bool thought_offline_peek(thought_offline_op_t *operation)
{
    if (!count || !operation) return false;
    *operation = operations[0];
    return true;
}

bool thought_offline_decode(const void *data, size_t size)
{
    const uint8_t *bytes = data;
    if (!bytes || size < 10 || get32(bytes) != QUEUE_MAGIC) return false;
    const unsigned saved = get16(bytes + 4);
    if (saved > THOUGHT_OFFLINE_LIMIT || size != 10 + saved * 16) return false;
    thought_offline_reset();
    for (unsigned i = 0; i < saved; i++) {
        const uint8_t *in = bytes + 10 + i * 16;
        thought_offline_op_t *op = &operations[i];
        memcpy(op->digest, in, 8);
        op->note = in[8];
        op->item = in[9];
        op->operation = in[10];
        op->id = get32(in + 12);
        if (op->note >= THOUGHT_BACKUP_LIMIT || op->item >= THOUGHT_CHECKLIST_LIMIT ||
            op->operation < 1 || op->operation > THOUGHT_OFFLINE_UNPIN ||
            (op->operation >= THOUGHT_OFFLINE_PIN && op->item) || !op->id || in[11]) {
            thought_offline_reset();
            return false;
        }
        for (unsigned previous = 0; previous < i; previous++) {
            if (operations[previous].id == op->id) {
                thought_offline_reset();
                return false;
            }
        }
    }
    count = saved;
    next_id = get32(bytes + 6);
    if (!next_id) next_id = 1;
    return true;
}

size_t thought_offline_encode(void *data, size_t capacity)
{
    const size_t size = 10 + count * 16;
    if (!data || capacity < size) return 0;
    uint8_t *out = data;
    put32(out, QUEUE_MAGIC);
    put16(out + 4, count);
    put32(out + 6, next_id);
    for (unsigned i = 0; i < count; i++) {
        uint8_t *record = out + 10 + i * 16;
        memcpy(record, operations[i].digest, 8);
        record[8] = operations[i].note;
        record[9] = operations[i].item;
        record[10] = operations[i].operation;
        record[11] = 0;
        put32(record + 12, operations[i].id);
    }
    return size;
}

bool thought_offline_append(unsigned note, unsigned item, unsigned operation, const uint8_t digest[8])
{
    if (count >= THOUGHT_OFFLINE_LIMIT || note >= THOUGHT_BACKUP_LIMIT ||
        item >= THOUGHT_CHECKLIST_LIMIT || operation < 1 || operation > THOUGHT_OFFLINE_UNPIN ||
        (operation >= THOUGHT_OFFLINE_PIN && item) || !digest) return false;
    thought_offline_op_t *op = &operations[count];
    memset(op, 0, sizeof(*op));
    memcpy(op->digest, digest, 8);
    op->note = note;
    op->item = item;
    op->operation = operation;
    op->id = next_id++;
    if (!next_id) next_id = 1;
    count++;
    return true;
}

bool thought_offline_acknowledge(uint32_t id)
{
    if (!count || operations[0].id != id) return false;
    memmove(operations, operations + 1, (count - 1) * sizeof(operations[0]));
    memset(&operations[--count], 0, sizeof(operations[0]));
    return true;
}

static const thought_offline_op_t *latest(const uint8_t digest[8], unsigned note, unsigned item)
{
    for (unsigned i = count; i > 0; i--) {
        const thought_offline_op_t *op = &operations[i - 1];
        if (op->note == note && op->item == item && !memcmp(op->digest, digest, 8)) return op;
    }
    return NULL;
}

bool thought_offline_pinned(const uint8_t digest[8], unsigned note, bool original)
{
    if (!digest || note >= THOUGHT_BACKUP_LIMIT) return original;
    for (unsigned i = count; i > 0; i--) {
        const thought_offline_op_t *op = &operations[i - 1];
        if (op->note != note || memcmp(op->digest, digest, 8)) continue;
        if (op->operation == THOUGHT_OFFLINE_PIN) return true;
        if (op->operation == THOUGHT_OFFLINE_UNPIN) return false;
    }
    return original;
}

unsigned thought_offline_apply(char *text, const uint8_t digest[8], unsigned note,
                               uint8_t source_items[THOUGHT_CHECKLIST_LIMIT])
{
    if (!text || !digest || note >= THOUGHT_BACKUP_LIMIT) return 0;
    unsigned original = 0, visible = 0;
    char *line = text;
    while (*line) {
        char *next = strchr(line, '\n');
        const native_text_line_kind_t kind = native_text_line_kind(line);
        if (kind == NATIVE_TEXT_PLAIN) {
            line = next ? next + 1 : line + strlen(line);
            continue;
        }
        const thought_offline_op_t *op = latest(digest, note, original);
        if (op && op->operation == 2) {
            char *following = next ? next + 1 : line + strlen(line);
            memmove(line, following, strlen(following) + 1);
            original++;
            continue;
        }
        if (op && op->operation <= 3 && (kind == NATIVE_TEXT_TODO || kind == NATIVE_TEXT_DONE))
            ((uint8_t *)line)[2] = op->operation == 1 ? 0xa0 : 0xa1;
        if (source_items && visible < THOUGHT_CHECKLIST_LIMIT) source_items[visible] = original;
        visible++;
        original++;
        line = next ? next + 1 : line + strlen(line);
    }
    return visible;
}
