"""Bounded PackBits-style encoding for monochrome page transfers."""

from functools import lru_cache


@lru_cache(maxsize=64)
def pack_page(page):
    output = bytearray()
    literal = bytearray()
    i = 0
    while i < len(page):
        end = i + 1
        while end < min(i + 130, len(page)) and page[end] == page[i]:
            end += 1
        count = end - i
        if count >= 3:
            if literal:
                output.append(len(literal) - 1)
                output.extend(literal)
                literal.clear()
            output.extend((0x80 | (count - 3), page[i]))
            i = end
        else:
            literal.append(page[i])
            i += 1
            if len(literal) == 128:
                output.append(127)
                output.extend(literal)
                literal.clear()
    if literal:
        output.append(len(literal) - 1)
        output.extend(literal)
    return bytes(output)
