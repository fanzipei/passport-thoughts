#include "thought_offline.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>

int main(void)
{
    const uint8_t digest[8] = {1, 2, 3, 4, 5, 6, 7, 8};
    const uint8_t other[8] = {8};
    char text[256];
    uint8_t source[THOUGHT_CHECKLIST_LIMIT];
    thought_offline_reset();
    assert(!thought_offline_count());
    assert(thought_offline_append(2, 0, 1, digest));
    assert(thought_offline_append(2, 1, 2, digest));
    assert(thought_offline_append(2, 2, 1, digest));
    assert(thought_offline_append(2, 2, 3, digest));
    strcpy(text, "采购：\n□ 买牛奶\n□ 买面包\n■ 取快递");
    assert(thought_offline_apply(text, digest, 2, source) == 2);
    assert(!strcmp(text, "采购：\n■ 买牛奶\n□ 取快递"));
    assert(source[0] == 0 && source[1] == 2);
    strcpy(text, "采购：\n□ 买牛奶\n□ 买面包\n■ 取快递");
    assert(thought_offline_apply(text, other, 2, NULL) == 3);
    assert(!strcmp(text, "采购：\n□ 买牛奶\n□ 买面包\n■ 取快递"));

    assert(!thought_offline_append(0, 1, THOUGHT_OFFLINE_PIN, digest));
    assert(!thought_offline_append(0, 0, THOUGHT_OFFLINE_UNPIN + 1, digest));
    assert(thought_offline_append(0, 0, THOUGHT_OFFLINE_PIN, digest));
    assert(thought_offline_pinned(digest, 0, false));
    assert(!thought_offline_pinned(other, 0, false));
    assert(!thought_offline_pinned(digest, 1, false));
    assert(thought_offline_append(0, 0, THOUGHT_OFFLINE_UNPIN, digest));
    assert(!thought_offline_pinned(digest, 0, true));
    strcpy(text, "采购：\n□ 买牛奶\n□ 买面包\n■ 取快递");
    assert(thought_offline_apply(text, digest, 0, NULL) == 3);
    assert(!strcmp(text, "采购：\n□ 买牛奶\n□ 买面包\n■ 取快递"));

    uint8_t blob[THOUGHT_OFFLINE_BLOB_MAX];
    const size_t size = thought_offline_encode(blob, sizeof(blob));
    assert(size == 10 + 6 * 16);
    thought_offline_reset();
    assert(thought_offline_decode(blob, size));
    assert(!thought_offline_pinned(digest, 0, true));
    thought_offline_op_t first;
    assert(thought_offline_peek(&first) && first.note == 2 && first.item == 0 && first.operation == 1);
    const uint32_t id = first.id;
    assert(!thought_offline_acknowledge(id + 1));
    assert(thought_offline_acknowledge(id) && thought_offline_count() == 5);
    assert(!thought_offline_decode(blob, size - 1) && thought_offline_count() == 5);
    puts("Offline operations: checklist, pin state, persistence and ACK PASS");
    return 0;
}
