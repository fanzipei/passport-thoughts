package io.github.passportlink.test;

import android.util.Xml;
import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class StudySources {
    private static final String ARXIV = "https://export.arxiv.org/api/query?";
    private static final Pattern ABSTRACT = Pattern.compile(
            "<blockquote[^>]*class=\"[^\"]*\\babstract\\b[^\"]*\"[^>]*>(.*?)</blockquote>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private StudySources() {}

    static List<JSONObject> seeds(JSONArray settings, String question) {
        List<JSONObject> selected = new ArrayList<>();
        String needle = question.toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", "");
        for (int i = 0; i < settings.length(); i++) {
            JSONObject item = settings.optJSONObject(i);
            JSONArray terms = item.optJSONArray("terms");
            boolean matched = false;
            for (int j = 0; j < terms.length(); j++)
                matched |= needle.contains(terms.optString(j).toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", ""));
            if (!matched) continue;
            JSONArray sources = item.optJSONArray("sources");
            for (int j = 0; j < sources.length(); j++) selected.add(sources.optJSONObject(j));
        }
        return selected;
    }

    static List<JSONObject> readSeed(JSONObject seed) throws Exception {
        String kind = seed.optString("kind"), title = seed.getString("title");
        List<JSONObject> rows = new ArrayList<>();
        if ("arxiv".equals(kind)) {
            String id = seed.getString("id");
            if (!id.matches("[0-9]{4}\\.[0-9]{4,5}")) return rows;
            String url = "https://arxiv.org/abs/" + id;
            Matcher abstractText = ABSTRACT.matcher(fetchText(url));
            if (abstractText.find()) StudyResearch.add(rows, title, url, "arXiv · preprint",
                    abstractText.group(1).replaceFirst("(?s)^\\s*<span[^>]*>Abstract:</span>", ""), "");
        } else if ("markdown".equals(kind)) {
            // These URLs are maintained in the packaged skill and never supplied by the model.
            String url = seed.getString("url");
            if (!url.startsWith("https://") || !url.endsWith(".md")) return rows;
            String markdown = fetchText(url);
            int heading = markdown.indexOf("\n# ");
            if (heading >= 0) markdown = markdown.substring(heading);
            StudyResearch.add(rows, title, url.substring(0, url.length() - 3), "Official documentation", markdown, "");
        }
        for (JSONObject row : rows) row.put("preferred", true);
        return rows;
    }

    private static String fetchText(String url) throws Exception {
        return new String(StudyClient.fetch(url, Collections.emptyMap(), null, 8000, 500_000), StandardCharsets.UTF_8);
    }

    static List<JSONObject> papers(String term) throws Exception {
        String query = "all:\"" + term.replace("\"", "") + "\"";
        String url = ARXIV + "search_query=" + URLEncoder.encode(query, "UTF-8") + "&max_results=4";
        byte[] bytes = StudyClient.fetch(url, Collections.emptyMap(), null, 8000, 300_000);
        XmlPullParser parser = Xml.newPullParser();
        parser.setInput(new ByteArrayInputStream(bytes), "UTF-8");
        List<JSONObject> result = new ArrayList<>();
        for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            if (event != XmlPullParser.START_TAG || !"entry".equals(parser.getName())) continue;
            int depth = parser.getDepth();
            String title = "", summary = "", id = "";
            for (event = parser.next(); event != XmlPullParser.END_DOCUMENT &&
                    !(event == XmlPullParser.END_TAG && parser.getDepth() == depth); event = parser.next()) {
                if (event != XmlPullParser.START_TAG || parser.getDepth() != depth + 1) continue;
                switch (parser.getName()) {
                    case "title": title = parser.nextText(); break;
                    case "summary": summary = parser.nextText(); break;
                    case "id": id = parser.nextText(); break;
                    default: break;
                }
            }
            Matcher paper = Pattern.compile("https?://arxiv\\.org/abs/([0-9]{4}\\.[0-9]{4,5})(v[0-9]+)?").matcher(id.trim());
            if (paper.matches())
                StudyResearch.add(result, title, "https://arxiv.org/abs/" + paper.group(1), "arXiv · preprint", summary, "");
        }
        return result;
    }
}
