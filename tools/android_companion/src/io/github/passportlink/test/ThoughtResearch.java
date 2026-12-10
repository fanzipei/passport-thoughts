package io.github.passportlink.test;

import android.text.Html;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Retrieves public references used only to supplement an existing thought. */
final class ThoughtResearch {
    private ThoughtResearch() {}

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
        JSONObject query = ThoughtClient.request(url, Collections.emptyMap(), null, 8000).optJSONObject("query");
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
        JSONArray rows = ThoughtClient.request(url, Collections.emptyMap(), null, 8000)
                .getJSONObject("message").getJSONArray("items");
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

    private static String first(JSONArray entries) { return entries == null ? "" : entries.optString(0); }

    static void add(List<JSONObject> result, String title, String url, String provider,
                    String excerpt, String image) throws Exception {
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

    private static String plain(String value, int limit) {
        if (value.contains("<") && value.matches("(?s).*<[/a-zA-Z][^>]*>.*") || value.contains("&amp;"))
            value = Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString();
        value = value.replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        return value.substring(0, value.offsetByCodePoints(0, Math.min(limit, value.codePointCount(0, value.length()))));
    }
}
