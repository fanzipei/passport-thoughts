package io.github.passportlink.test;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.Html;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

final class StudyResearch {
    private final Context context;
    private final StudyClient client;

    StudyResearch(Context context) throws Exception {
        this.context = context;
        client = new StudyClient(context);
    }

    JSONObject run(String question) throws Exception {
        question = plain(question, 500);
        if (question.isEmpty()) throw new IOException("没有识别到清晰语音。");
        JSONObject plan = client.complete(prompt("planner"), question, 1280);
        List<JSONObject> sources = StudyQuality.shortlist(collect(plan, question), plan.optJSONArray("anchors"));
        if (sources.size() < 2) throw new IOException("检索到的资料不足。请检查手机网络，或换个具体主题。");
        JSONArray evidence = new JSONArray();
        for (int i = 0; i < sources.size(); i++) {
            JSONObject copy = new JSONObject(sources.get(i).toString()).put("id", i + 1);
            copy.put("has_image", !copy.optString("image").isEmpty());
            copy.remove("image");
            copy.remove("preferred");
            evidence.put(copy);
        }
        JSONObject input = new JSONObject().put("topic", question).put("sources", evidence);
        String rules = prompt("composer");
        List<String> problems = new ArrayList<>();
        JSONObject result = null;
        JSONArray cards = new JSONArray();
        try {
            result = client.complete(rules, input.toString(), 4096);
            cards = validate(result, sources, problems);
        } catch (StudyClient.InvalidCompletion e) {
            problems.add("上一版 JSON 不完整或无法解析。只生成四张卡，每张附一条短原文引用，写完所有字段后再结束。正确转义引号");
        }
        if (!problems.isEmpty()) {
            if (result != null) input.put("draft", result);
            input.put("revision_notes", new JSONArray(problems));
            result = client.complete(rules + "\n按 revision_notes 逐项修订，返回完整卡组。draft 中的内容仍需核实。",
                    input.toString(), 4096);
            problems.clear();
            cards = validate(result, sources, problems);
        }
        if (!problems.isEmpty()) throw new IOException("资料不足以生成有依据的卡片。可以缩小主题后重试。");
        boolean includedImage = false;
        for (int index = 0; index < cards.length(); index++) {
            JSONObject card = cards.getJSONObject(index);
            int ref = card.optInt("image_ref");
            card.remove("image_ref");
            if (ref < 1 || includedImage) continue;
            String encoded = thumbnail(sources.get(ref - 1).optString("image"));
            if (!encoded.isEmpty()) {
                card.put("image", encoded);
                includedImage = true;
            }
        }
        Set<Integer> used = StudyQuality.usedSources(cards);
        JSONArray citedSources = new JSONArray();
        for (int i = 0; i < evidence.length(); i++) {
            if (!used.contains(i + 1)) continue;
            JSONObject cited = evidence.getJSONObject(i);
            cited.remove("excerpt");
            citedSources.put(cited);
        }
        String title = plain(result.optString("title"), 20);
        return new JSONObject().put("id", UUID.randomUUID().toString()).put("query", question)
                .put("created", java.time.Instant.now().toString()).put("summary", plain(result.optString("summary"), 90))
                .put("title", title.isEmpty() ? plain(question, 20) : title).put("cards", cards).put("sources", citedSources);
    }

    private String prompt(String name) throws IOException {
        int resource = context.getResources().getIdentifier("study_" + name, "raw", context.getPackageName());
        if (resource == 0) throw new IOException("安装包缺少闪学卡生成规则。");
        try (InputStream input = context.getResources().openRawResource(resource)) {
            return new String(StudyClient.read(input, 20_000), StandardCharsets.UTF_8).replaceFirst("^\ufeff", "");
        }
    }

    private List<JSONObject> collect(JSONObject plan, String question) throws Exception {
        List<Callable<List<JSONObject>>> searches = new ArrayList<>();
        JSONArray seeds = new JSONArray(prompt("source_seeds"));
        for (JSONObject seed : StudySources.seeds(seeds, question)) searches.add(() -> StudySources.readSeed(seed));
        String paperTerm = plain(plan.optString("paper_term"), 70);
        if (!paperTerm.isEmpty()) searches.add(() -> StudySources.papers(paperTerm));
        for (String language : new String[] {"zh", "en"}) {
            JSONArray terms = plan.optJSONArray(language);
            List<String> unique = new ArrayList<>();
            for (int i = 0; terms != null && i < Math.min(terms.length(), 4); i++) {
                String term = plain(terms.optString(i), 96);
                if (!term.isEmpty() && !unique.contains(term) && unique.size() < 2) unique.add(term);
            }
            if (unique.isEmpty()) unique.add(question);
            for (String term : unique) {
                searches.add(() -> wiki(language, term));
                if ("en".equals(language)) searches.add(() -> crossref(term));
                if (!client.searchKey.isEmpty()) searches.add(() -> brave(term, client.searchKey));
            }
        }
        List<List<JSONObject>> groups = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (Future<List<JSONObject>> task : pool.invokeAll(searches, 19, TimeUnit.SECONDS)) {
                if (!task.isCancelled()) {
                    try { groups.add(task.get()); }
                    catch (java.util.concurrent.ExecutionException ignored) { }
                }
            }
        } finally {
            pool.shutdownNow();
        }
        Map<String, JSONObject> seen = new LinkedHashMap<>();
        for (int rank = 0; rank < 4; rank++) {
            for (List<JSONObject> group : groups) {
                if (rank >= group.size()) continue;
                JSONObject source = group.get(rank);
                seen.putIfAbsent(source.getString("url").split("#", 2)[0], source);
            }
        }
        return new ArrayList<>(seen.values());
    }

    private static String encode(String value) throws IOException { return URLEncoder.encode(value, "UTF-8"); }

    static JSONArray thoughtSources(String term) throws Exception {
        List<JSONObject> found = new ArrayList<>();
        try { found.addAll(wiki("zh", term)); } catch (Exception ignored) { }
        try { found.addAll(wiki("en", term)); } catch (Exception ignored) { }
        try { found.addAll(crossref(term)); } catch (Exception ignored) { }
        JSONArray output = new JSONArray();
        Set<String> urls = new HashSet<>();
        for (JSONObject source : found) {
            if (!urls.add(source.optString("url"))) continue;
            source.remove("image");
            output.put(source.put("id", output.length() + 1));
            if (output.length() == 6) break;
        }
        return output;
    }

    private static List<JSONObject> wiki(String language, String term) throws Exception {
        String host = language + ".wikipedia.org";
        String url = "https://" + host + "/w/api.php?action=query&generator=search&gsrnamespace=0&gsrlimit=3"
                + "&prop=extracts%7Cinfo%7Cpageimages&inprop=url&exintro=1&explaintext=1&exchars=1500"
                + "&piprop=thumbnail&pithumbsize=400&pilicense=free&format=json&formatversion=2&gsrsearch=" + encode(term);
        JSONObject query = StudyClient.request(url, Collections.emptyMap(), null, 8000).optJSONObject("query");
        JSONArray pages = query == null ? null : query.optJSONArray("pages");
        List<JSONObject> result = new ArrayList<>();
        for (int i = 0; pages != null && i < pages.length(); i++) {
            JSONObject row = pages.getJSONObject(i);
            JSONObject thumbnail = row.optJSONObject("thumbnail");
            add(result, row.optString("title"), row.optString("fullurl"), "Wikipedia (" + language + ")",
                    row.optString("extract"), thumbnail == null ? "" : thumbnail.optString("source"));
        }
        return result;
    }

    private static List<JSONObject> crossref(String term) throws Exception {
        String url = "https://api.crossref.org/works?rows=5&filter=has-abstract:true"
                + "&select=title,DOI,abstract,container-title&query.bibliographic=" + encode(term);
        JSONArray rows = StudyClient.request(url, Collections.emptyMap(), null, 8000).getJSONObject("message").getJSONArray("items");
        List<JSONObject> result = new ArrayList<>();
        for (int i = 0; i < rows.length() && result.size() < 3; i++) {
            JSONObject row = rows.getJSONObject(i);
            String doi = row.optString("DOI");
            if (doi.isEmpty()) continue;
            add(result, first(row.optJSONArray("title")), "https://doi.org/" + encode(doi).replace("%2F", "/"),
                    "Crossref · " + plain(first(row.optJSONArray("container-title")), 70), row.optString("abstract"), "");
        }
        return result;
    }

    private static List<JSONObject> brave(String term, String key) throws Exception {
        String url = "https://api.search.brave.com/res/v1/web/search?count=5&extra_snippets=true&q=" + encode(term);
        JSONObject response = StudyClient.request(url, Collections.singletonMap("X-Subscription-Token", key), null, 8000);
        JSONObject web = response.optJSONObject("web");
        JSONArray rows = web == null ? null : web.optJSONArray("results");
        List<JSONObject> result = new ArrayList<>();
        for (int i = 0; rows != null && i < rows.length() && result.size() < 4; i++) {
            JSONObject row = rows.getJSONObject(i);
            JSONArray snippets = row.optJSONArray("extra_snippets");
            StringBuilder excerpt = new StringBuilder(row.optString("description"));
            for (int j = 0; snippets != null && j < snippets.length(); j++) excerpt.append(' ').append(snippets.optString(j));
            add(result, row.optString("title"), row.optString("url"), "Brave Search", excerpt.toString(), "");
        }
        return result;
    }

    private static String first(JSONArray entries) { return entries == null ? "" : entries.optString(0); }

    static void add(List<JSONObject> result, String title, String url, String provider, String excerpt, String image) throws Exception {
        title = plain(title, 160);
        excerpt = plain(excerpt, 1300);
        URI address;
        try { address = URI.create(url); }
        catch (IllegalArgumentException e) { return; }
        if (!"https".equals(address.getScheme()) || address.getHost() == null || address.getUserInfo() != null ||
                title.isEmpty() || excerpt.isEmpty()) return;
        result.add(new JSONObject().put("title", title).put("url", url).put("provider", provider)
                .put("excerpt", excerpt).put("image", image));
    }

    private static JSONArray validate(JSONObject result, List<JSONObject> sources, List<String> problems) throws Exception {
        if (result.optBoolean("insufficient_evidence")) throw new IOException("检索到的资料无法回答这个问题。可以缩小主题后重试。");
        JSONArray cards = new JSONArray(), raw = result.optJSONArray("cards");
        Set<String> titles = new HashSet<>(), takeaways = new HashSet<>();
        if (raw == null || raw.length() < 4 || raw.length() > 6) problems.add("卡组须恰好有四至六张卡");
        for (int i = 0; raw != null && i < Math.min(raw.length(), 6); i++) {
            JSONObject item = raw.optJSONObject(i);
            String prefix = "第 " + (i + 1) + " 张：";
            if (item == null) { problems.add(prefix + "须为卡片对象"); continue; }
            String issue = StudyQuality.layoutProblem(item);
            if (!issue.isEmpty()) { problems.add(prefix + issue); continue; }
            if (StudyQuality.repeats(item, titles, takeaways)) { problems.add(prefix + "重复前面标题或结论"); continue; }
            List<Integer> added = StudyQuality.supportedRefs(item, sources);
            if (added.isEmpty()) { problems.add(prefix + "引用真实来源，原文短句须在对应 excerpt 中逐字找到"); continue; }
            String title = plain(item.optString("title"), 28);
            String takeaway = plain(item.optString("takeaway"), 62);
            JSONArray points = strings(item.optJSONArray("points"), 2, 52);
            JSONObject card = new JSONObject().put("title", title).put("takeaway", takeaway)
                    .put("points", points).put("refs", new JSONArray(added));
            JSONObject table = item.optJSONObject("table"), formula = item.optJSONObject("formula");
            JSONArray headings = table == null ? new JSONArray() : strings(table.optJSONArray("headers"), 5, 10);
            JSONArray cells = table == null ? null : table.optJSONArray("rows");
            JSONArray rows = new JSONArray();
            for (int j = 0; cells != null && j < Math.min(cells.length(), 4); j++) {
                JSONArray row = cells.optJSONArray(j);
                if (row != null && row.length() == headings.length()) {
                    JSONArray values = strings(row, 5, 14);
                    if (values.length() == headings.length()) rows.put(values);
                }
            }
            if (headings.length() >= 2 && rows.length() > 0) card.put("table", new JSONObject().put("headers", headings).put("rows", rows));
            else if (formula != null) {
                JSONObject math = new JSONObject();
                for (String field : new String[] {"expression", "left", "numerator", "denominator", "right"})
                    math.put(field, plain(formula.optString(field), 38));
                if (!math.optString("expression").isEmpty() ||
                        !math.optString("numerator").isEmpty() && !math.optString("denominator").isEmpty())
                    card.put("formula", math);
            } else if (added.contains(item.optInt("image_ref"))) {
                card.put("image_ref", item.optInt("image_ref")).put("caption", plain(item.optString("caption", takeaway), 42));
            } else {
                JSONArray steps = strings(item.optJSONArray("diagram"), 3, 12);
                if (steps.length() >= 2) card.put("diagram", steps);
            }
            cards.put(card);
        }
        if (StudyQuality.usedSources(cards).size() < 2) problems.add("整组须使用至少两份直接相关的资料");
        return cards;
    }

    private static JSONArray strings(JSONArray raw, int count, int limit) {
        JSONArray result = new JSONArray();
        for (int i = 0; raw != null && i < Math.min(raw.length(), count); i++) {
            Object value = raw.opt(i);
            String text = value instanceof String ? plain((String) value, limit) : "";
            if (!text.isEmpty()) result.put(text);
        }
        return result;
    }

    private static String plain(String value, int limit) {
        if (value.contains("<") && value.matches("(?s).*<[/a-zA-Z][^>]*>.*") || value.contains("&amp;"))
            value = Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString();
        value = value.replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        return value.substring(0, value.offsetByCodePoints(0, Math.min(limit, value.codePointCount(0, value.length()))));
    }

    private static String thumbnail(String url) {
        if (url.isEmpty()) return "";
        try {
            URI uri = URI.create(url);
            if (!"https".equals(uri.getScheme()) || !"upload.wikimedia.org".equals(uri.getHost()) ||
                    uri.getUserInfo() != null || uri.getPort() != -1 || !uri.getPath().startsWith("/wikipedia/")) return "";
            byte[] input = StudyClient.fetch(url, Collections.emptyMap(), null, 5000, 800_000);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(input, 0, input.length, bounds);
            if (bounds.outWidth < 1 || bounds.outHeight < 1 || (long) bounds.outWidth * bounds.outHeight > 4_000_000) return "";
            Bitmap decoded = BitmapFactory.decodeByteArray(input, 0, input.length);
            if (decoded == null) return "";
            float ratio = Math.min(1f, Math.min(216f / decoded.getWidth(), 160f / decoded.getHeight()));
            Bitmap scaled = Bitmap.createScaledBitmap(decoded, Math.max(1, Math.round(decoded.getWidth() * ratio)),
                    Math.max(1, Math.round(decoded.getHeight() * ratio)), true);
            try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                scaled.compress(Bitmap.CompressFormat.JPEG, 60, output);
                return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP);
            } finally {
                if (scaled != decoded) scaled.recycle();
                decoded.recycle();
            }
        } catch (Exception ignored) { return ""; }
    }
}
