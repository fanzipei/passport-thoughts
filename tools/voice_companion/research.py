"""Bounded source-backed research and structured study cards."""
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from datetime import datetime, timezone
import base64
import html
from io import BytesIO
from pathlib import Path
import json
import re
from urllib.parse import quote, urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener, urlopen
from uuid import uuid4

RULES = Path(__file__).resolve().parents[2] / "skills" / "passport-study-cards" / "references"


@dataclass(frozen=True)
class Source:
    title: str
    url: str
    provider: str
    excerpt: str
    image_url: str = ""


def clean(value, limit):
    if not isinstance(value, str):
        return ""
    value = html.unescape(re.sub(r"<[^>]+>", " ", value))
    value = re.sub(r"[\x00-\x1f\x7f]+", " ", value)
    return re.sub(r"\s+", " ", value).strip()[:limit]


def get_json(base, params, headers=None):
    query = urlencode(params)
    request = Request(base + "?" + query, headers={
        "User-Agent": "PassportStudy/0.1 (personal study and source attribution)",
        "Accept": "application/json", **(headers or {}),
    })
    with urlopen(request, timeout=8) as response:
        body = response.read(2_000_001)
    if len(body) > 2_000_000:
        raise ValueError("Source response exceeded size limit")
    return json.loads(body)


def wiki(query, language):
    base = f"https://{language}.wikipedia.org"
    data = get_json(base + "/w/api.php", dict(
        action="query", generator="search", gsrsearch=query, gsrnamespace=0, gsrlimit=3,
        prop="extracts|info|pageimages", inprop="url", exintro=1, explaintext=1, exchars=1500,
        piprop="thumbnail", pithumbsize=400, pilicense="free",
        format="json", formatversion=2,
    ))
    return [
        Source(clean(page.get("title"), 160), page.get("fullurl") or
               base + "/wiki/" + quote(page["title"].replace(" ", "_")),
               f"Wikipedia ({language})", clean(page.get("extract"), 1400),
               page.get("thumbnail", {}).get("source", ""))
        for page in data.get("query", {}).get("pages", []) if clean(page.get("extract"), 10)
    ]


def crossref(query):
    data = get_json("https://api.crossref.org/works", {
        "query.bibliographic": query, "rows": 5, "filter": "has-abstract:true",
        "select": "title,DOI,abstract,container-title",
    })
    sources = []
    for entry in data.get("message", {}).get("items", []):
        abstract = clean(entry.get("abstract"), 1300)
        title = clean((entry.get("title") or [""])[0], 160)
        doi = entry.get("DOI", "")
        if abstract and title and doi:
            sources.append(Source(title, "https://doi.org/" + quote(doi, safe="/"),
                                  "Crossref · " + clean((entry.get("container-title") or ["abstract"])[0], 70),
                                  abstract))
    return sources[:3]


def brave(query, key):
    data = get_json("https://api.search.brave.com/res/v1/web/search",
                    {"q": query, "count": 6, "extra_snippets": "true"},
                    {"X-Subscription-Token": key})
    output = []
    for page in data.get("web", {}).get("results", []):
        url = page.get("url", "")
        excerpt = clean(" ".join([page.get("description", ""), *page.get("extra_snippets", [])]), 1300)
        title = clean(page.get("title"), 160)
        parts = urlsplit(url)
        if parts.scheme == "https" and parts.hostname and title and excerpt:
            output.append(Source(title, url, "Brave Search · " + parts.hostname, excerpt))
    return output[:4]


def collect(plan, brave_key):
    jobs = []
    for term in plan["zh"]:
        jobs.append((wiki, term, "zh"))
    for term in plan["en"]:
        jobs.extend(((wiki, term, "en"), (crossref, term)))
    if brave_key:
        jobs.extend((brave, term, brave_key) for term in (*plan["zh"], *plan["en"]))
    groups = []
    with ThreadPoolExecutor(max_workers=8) as pool:
        for job in [pool.submit(f, *args) for f, *args in jobs]:
            try:
                groups.append(job.result())
            except (OSError, ValueError, TypeError, KeyError):
                groups.append([])
    seen = set()
    sources = []
    # Take the highest-ranked item from each query before taking lower ranks.
    for rank in range(4):
        for group in groups:
            if rank >= len(group):
                continue
            item = group[rank]
            url = item.url.split("#", 1)[0]
            if url in seen:
                continue
            seen.add(url)
            sources.append(item)
            if len(sources) == 12:
                return sources
    return sources


def plan_queries(value, question):
    plan = {}
    for language in ("zh", "en"):
        values = value.get(language)
        if not isinstance(values, list):
            values = []
        terms = dict.fromkeys(clean(term, 96) for term in values[:4])
        plan[language] = [key for key in terms if key][:2] or [question]
    return plan


def validate_cards(result, source_count):
    cards = []
    raw = result.get("cards")
    if not isinstance(raw, list):
        raise ValueError("Model did not return any study cards")
    for item in raw[:6]:
        if not isinstance(item, dict):
            continue
        title = clean(item.get("title"), 18)
        takeaway = clean(item.get("takeaway"), 54)
        points = item.get("points")
        refs = item.get("refs")
        points = [clean(point, 48) for point in points[:2]] if isinstance(points, list) else []
        normalized_refs = []
        if isinstance(refs, list):
            for ref in refs:
                if isinstance(ref, str) and re.fullmatch(r"\[?\d{1,2}\]?", ref.strip()):
                    ref = int(ref.strip().strip("[]"))
                if type(ref) is int and 1 <= ref <= source_count and ref not in normalized_refs:
                    normalized_refs.append(ref)
        refs = normalized_refs
        if title and takeaway and all(points) and len(points) == 2 and refs:
            card = dict(title=title, takeaway=takeaway, points=points, refs=refs[:4])
            table = item.get("table")
            formula = item.get("formula")
            diagram = item.get("diagram")
            if isinstance(table, dict) and isinstance(table.get("headers"), list) and isinstance(table.get("rows"), list):
                heads = [clean(v, 10) for v in table["headers"][:5]]
                rows = [[clean(cell, 20) for cell in row] for row in table["rows"][:4]
                        if isinstance(row, list) and len(row) == len(heads)]
                if 2 <= len(heads) <= 5 and all(heads) and rows:
                    card["table"] = {"headers": heads, "rows": rows}
            elif isinstance(formula, dict):
                fields = {key: clean(formula.get(key), 42) for key in
                          ("expression", "left", "numerator", "denominator", "right")}
                if fields["expression"] or (fields["numerator"] and fields["denominator"]):
                    card["formula"] = fields
            elif type(item.get("image_ref")) is int and item["image_ref"] in refs:
                card["image_ref"] = item["image_ref"]
                card["caption"] = clean(item.get("caption"), 48) or takeaway
            elif isinstance(diagram, list):
                steps = [clean(step, 12) for step in diagram[:3]]
                if len(steps) >= 2 and all(steps):
                    card["diagram"] = steps
            cards.append(card)
    if len(cards) < 4:
        raise ValueError("Model returned fewer than four cards with source references")
    return cards


class NoImageRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def source_image(url):
    from PIL import Image
    try:
        uri = urlsplit(url)
        if uri.scheme != "https" or uri.netloc != "upload.wikimedia.org" or not uri.path.startswith("/wikipedia/"):
            return None
        request = Request(url, headers={"User-Agent": "PassportStudy/0.1 (source thumbnail)"})
        with build_opener(NoImageRedirect).open(request, timeout=5) as response:
            if not response.headers.get("Content-Type", "").startswith("image/"):
                return None
            raw = response.read(800_001)
        if len(raw) > 800_000:
            return None
        with Image.open(BytesIO(raw)) as image:
            if image.width * image.height > 4_000_000:
                return None
            image.thumbnail((216, 144))
            output = BytesIO()
            image.convert("L").save(output, "JPEG", quality=55)
            return base64.b64encode(output.getvalue()).decode("ascii")
    except (OSError, ValueError, Image.DecompressionBombError):
        return None


class Research:
    def __init__(self, kimi, brave_key=None, collector=collect):
        self.kimi = kimi
        self.brave_key = brave_key
        self.collector = collector

    def run(self, question):
        question = clean(question, 500)
        if not question:
            raise ValueError("No learning request")
        planned = self.kimi.complete_json([
            {"role": "system", "content": (RULES / "planner.txt").read_text(encoding="utf-8-sig")}, {"role": "user", "content": question}
        ], max_tokens=1280)
        plan = plan_queries(planned, question)
        sources = self.collector(plan, self.brave_key)
        if len(sources) < 2:
            raise ValueError("Fewer than two relevant sources were retrieved")
        material = [{"id": i, "title": source.title, "url": source.url, "provider": source.provider,
                     "excerpt": source.excerpt, "has_image": bool(source.image_url)}
                    for i, source in enumerate(sources, 1)]
        result = self.kimi.complete_json([
            {"role": "system", "content": (RULES / "composer.txt").read_text(encoding="utf-8-sig")},
            {"role": "user", "content": json.dumps({"topic": question, "sources": material}, ensure_ascii=False)}
        ], max_tokens=3600)
        try:
            cards = validate_cards(result, len(sources))
        except ValueError:
            result = self.kimi.complete_json([
                {"role": "system", "content": (RULES / "composer.txt").read_text(encoding="utf-8-sig") +
                    "\n上一版结构校验失败。重写 JSON，至少四张，每张都必须有恰好两个非空字符串要点和至少一个整数来源编号。"
                    "即使使用表格、公式、图片，也不能省略 points、takeaway 或 refs。"},
                {"role": "user", "content": json.dumps({"topic": question, "sources": material,
                                                   "draft": result}, ensure_ascii=False)}
            ], max_tokens=3600)
            cards = validate_cards(result, len(sources))
        included_image = False
        for card in cards:
            image_id = card.pop("image_ref", None)
            if image_id and not included_image:
                encoded = source_image(sources[image_id - 1].image_url)
                if encoded:
                    card["image"] = encoded
                    included_image = True
        return dict(id=str(uuid4()), created=datetime.now(timezone.utc).isoformat(), query=question,
                    title=clean(result.get("title"), 20) or question[:20],
                    summary=clean(result.get("summary"), 90), cards=cards,
                    sources=[{k: v for k, v in src.items() if k != "excerpt"} for src in material])
