"""Render Markdown to 216 x 232 monochrome pages for the Passport."""
from __future__ import annotations

from functools import lru_cache
from io import BytesIO
import http.client
import ipaddress
import os
from pathlib import Path
import re
import socket
from urllib.parse import quote, urlsplit

from markdown_it import MarkdownIt
from PIL import Image, ImageDraw, ImageFont

WIDTH, HEIGHT = 216, 232
PAGE_BYTES = WIDTH * HEIGHT // 8
LIMIT = 48
PARSER = MarkdownIt("commonmark", {"html": False}).enable("table")
STRONG = re.compile(r"\*\*\*?([^*\n]+?)\*\*\*?|__([^_\n]+?)__")
UNMATCHED = re.compile(r"(?:\*\*\*?|__)(?=[^\s])|(?<=[^\s])(?:\*\*\*?|__)")
NO_LINE_START = frozenset("，。！？、：；）》】」』’”％")
NO_LINE_END = frozenset("（《【「『‘“")
FOLLOW_TOP, FOLLOW_STEP = 36, 62


def relaxed_strong(state, silent):
    """Pair bold markers in model prose before the strict emphasis matcher."""
    if silent or state.src[state.pos:state.pos + 2] not in ("**", "__"):
        return False
    match = STRONG.match(state.src, state.pos, state.posMax)
    if not match:
        return False
    group = 1 if match[1] is not None else 2
    raw = match[group]
    content = raw.strip()
    if not content:
        return False
    state.push("strong_open", "strong", 1)
    nested = []
    state.md.inline.parse(content, state.md, state.env, nested)
    for child in nested:
        token = state.push(child.type, child.tag, child.nesting)
        token.content, token.attrs, token.children = child.content, child.attrs, child.children
        token.markup, token.info, token.meta = child.markup, child.info, child.meta
    state.push("strong_close", "strong", -1)
    state.pos = match.end()
    return True


PARSER.inline.ruler.before("emphasis", "passport_strong", relaxed_strong)


def prose_spans(text, bold=False):
    """Recover bold left literal by CommonMark's punctuation/whitespace rules."""
    text = text.replace(r"\**", "**").replace(r"\*\*", "**")
    offset = 0
    for match in STRONG.finditer(text):
        if match.start() > offset:
            yield UNMATCHED.sub("", text[offset:match.start()]), bold
        yield (match[1] or match[2]).strip(), True
        offset = match.end()
    if offset < len(text):
        yield UNMATCHED.sub("", text[offset:]), bold


@lru_cache(maxsize=12)
def font(size, bold=False):
    if os.name == "nt":
        fonts = Path(os.environ.get("WINDIR", "C:/Windows")) / "Fonts"
        return ImageFont.truetype(str(fonts / ("msyhbd.ttc" if bold else "msyh.ttc")), size)
    fonts = Path("/usr/share/fonts/opentype/noto")
    return ImageFont.truetype(str(fonts / ("NotoSansCJK-Bold.ttc" if bold else "NotoSansCJK-Regular.ttc")),
                              size, index=2)


def fetch_image(url):
    """Fetch only bounded public HTTPS images, without redirects or credentials."""
    try:
        u = urlsplit(url)
        if u.scheme != "https" or not u.hostname or u.username or u.password or u.port not in (None, 443):
            return None
        ip = socket.getaddrinfo(u.hostname, 443, type=socket.SOCK_STREAM)[0][4][0]
        if not ipaddress.ip_address(ip).is_global:
            return None
        conn = http.client.HTTPSConnection(u.hostname, timeout=4)
        conn._create_connection = lambda address, timeout, source_address: socket.create_connection(
            (ip, address[1]), timeout, source_address
        )
        with_connection = conn
        try:
            path = quote(u.path or "/", safe="/%:@!$&'()*+,;=-._~")
            if u.query:
                path += "?" + quote(u.query, safe="%=&+/:?,-._~")
            conn.request("GET", path)
            response = conn.getresponse()
            if response.status != 200 or not response.getheader("Content-Type", "").startswith("image/"):
                return None
            data = response.read(1_000_001)
            if len(data) > 1_000_000:
                return None
        finally:
            with_connection.close()
        with Image.open(BytesIO(data)) as image:
            if image.width * image.height > 4_000_000:
                return None
            image.thumbnail((WIDTH - 10, 160))
            return image.convert("L")
    except (OSError, ValueError, IndexError, http.client.HTTPException, Image.DecompressionBombError):
        return None


def wrap(spans, width, size):
    chars = [(ch, font(size, bold)) for text, bold in spans for ch in text]
    start = 0
    while start < len(chars):
        line, used = [], 0
        end = start
        while end < len(chars):
            ch, face = chars[end]
            if ch == "\n":
                break
            advance = face.getlength(ch)
            if line and used + advance > width:
                if len(line) > 1 and (ch in NO_LINE_START or line[-1][0] in NO_LINE_END):
                    line.pop()
                    end -= 1
                elif ch.isascii() and (ch.isalnum() or ch in "-_"):
                    tail = len(line)
                    while tail:
                        previous = line[tail - 1][0]
                        if not previous.isascii() or not (previous.isalnum() or previous in "-_"):
                            break
                        tail -= 1
                    if 0 < tail < len(line):
                        end -= len(line) - tail
                        del line[tail:]
                break
            line.append((ch, face, used))
            used += advance
            end += 1
        if line:
            yield line
        start = end + (end < len(chars) and chars[end][0] == "\n")


class Pages:
    def __init__(self):
        self.pages = []
        self.new_page()

    def new_page(self):
        if len(self.pages) >= LIMIT:
            return False
        self.image = Image.new("L", (WIDTH, HEIGHT), 255)
        self.draw = ImageDraw.Draw(self.image)
        self.pages.append(self.image)
        self.y = 3
        return True

    def reserve(self, height):
        return self.y + height <= HEIGHT - 3 or self.new_page()

    def text(self, spans, size=17, inset=5):
        for line in wrap(spans, WIDTH - 2 * inset, size):
            if not self.reserve(size + 6):
                break
            self.line(line, inset, self.y)
            self.y += size + 6

    def line(self, line, x, y):
        baseline = y + max((face.getmetrics()[0] for _, face, _ in line), default=0) - 2
        for ch, face, offset in line:
            self.draw.text((x + offset, baseline), ch, font=face, fill=0, anchor="ls")

    def image_block(self, image, alt):
        if image is None:
            self.text([(f"[图片] {alt}" if alt else "[图片无法加载]", False)], 14)
        elif self.reserve(image.height + 6):
            self.image.paste(image.convert("1").convert("L"), ((WIDTH - image.width) // 2, self.y))
            self.y += image.height + 6

    def table(self, rows):
        if not rows:
            return
        columns = len(rows[0])
        # Wide tables become labeled records so values remain readable.
        if columns > 3:
            for row in rows[1:]:
                for header, value in zip(rows[0], row):
                    self.text([*prose_spans(header + "：", True), *prose_spans(value)], 15)
                self.y += 5
            return
        width = (WIDTH - 10) // columns
        for i, row in enumerate(rows):
            cells = [list(wrap(prose_spans(cell, i == 0), width - 8, 15)) for cell in row]
            for n in range(max(1, *(len(cell) for cell in cells))):
                if not self.reserve(22):
                    return
                for c, cell in enumerate(cells):
                    x = 5 + c * width
                    self.draw.rectangle((x, self.y, x + width, self.y + 22), fill=255, outline=0)
                    if n < len(cell):
                        self.line(cell[n], x + 4, self.y + 3)
                self.y += 22
        self.y += 6

    def bitmap_pages(self):
        return [image.convert("1", dither=Image.Dither.NONE).tobytes() for image in self.pages]


def render(question, markdown, image_loader=fetch_image):
    pages = Pages()
    pages.text([("问题", True)], 13)
    pages.text([(question, True)])
    pages.y += 8
    rows = None
    row = []
    heading = False
    bullet = ""
    image_count = 0
    for token in PARSER.parse(markdown):
        if token.type == "table_open":
            rows = []
        elif token.type == "tr_open":
            row = []
        elif token.type == "tr_close" and rows is not None:
            rows.append(row)
        elif token.type == "table_close":
            pages.table(rows)
            rows = None
        elif token.type == "heading_open":
            heading = True
        elif token.type == "heading_close":
            heading = False
        elif token.type == "list_item_open":
            bullet = "• "
        elif token.type == "inline":
            if rows is not None:
                row.append("".join(t.content for t in token.children if t.type in ("text", "code_inline")))
                continue
            spans = [(bullet, False)] if bullet else []
            bullet = ""
            depth = 0
            size = 19 if heading else 17
            for child in token.children:
                if child.type == "strong_open":
                    depth += 1
                elif child.type == "strong_close":
                    depth = max(0, depth - 1)
                elif child.type == "text":
                    spans.extend(prose_spans(child.content, heading or depth > 0))
                elif child.type == "code_inline":
                    spans.append((child.content, heading or depth > 0))
                elif child.type in ("softbreak", "hardbreak"):
                    spans.append(("\n", False))
                elif child.type == "image":
                    pages.text(spans, size)
                    spans = []
                    image_count += 1
                    image = image_loader(child.attrGet("src")) if image_count <= 3 else None
                    pages.image_block(image, child.content)
            pages.text(spans, size)
            pages.y += 5
        elif token.type in ("fence", "code_block"):
            pages.text([(token.content, False)], 13, 10)
            pages.y += 5
    return pages.bitmap_pages()


def suggestions_page(questions, selected):
    pages = Pages()
    pages.text([("继续追问", True)], 19)
    for i, question in enumerate(questions):
        y = FOLLOW_TOP + i * FOLLOW_STEP
        if i == selected:
            pages.draw.polygon(((4, y + 5), (4, y + 15), (11, y + 10)), fill=0)
        for row, line in enumerate(wrap(prose_spans(f"{i + 1}. {question}"), WIDTH - 23, 15)):
            if row == 3:
                break
            pages.line(line, 17, y + row * 19)
    return pages.bitmap_pages()[0]
