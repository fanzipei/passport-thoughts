package io.github.passportlink.test;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class StudyQuality {
    private StudyQuality() {}

    static List<JSONObject> shortlist(List<JSONObject> candidates, JSONArray rawAnchors) {
        List<String> anchors = new ArrayList<>();
        for (int i = 0; rawAnchors != null && i < rawAnchors.length() && anchors.size() < 6; i++) {
            String value = comparable(rawAnchors.optString(i));
            if (length(value) >= 2 && length(value) <= 45 && !anchors.contains(value)) anchors.add(value);
        }
        List<JSONObject> ranked = new ArrayList<>(candidates);
        ranked.sort((left, right) -> Integer.compare(relevance(right, anchors), relevance(left, anchors)));
        List<JSONObject> selected = new ArrayList<>();
        for (JSONObject source : ranked) {
            if (!anchors.isEmpty() && relevance(source, anchors) == 0) break;
            selected.add(source);
            if (selected.size() == 8) break;
        }
        return selected;
    }

    private static int relevance(JSONObject source, List<String> anchors) {
        String title = comparable(source.optString("title"));
        String excerpt = comparable(source.optString("excerpt"));
        int score = source.optBoolean("preferred") ? 25 : 0;
        for (String term : anchors) {
            if (containsTerm(title, term)) score += term.length() <= 3 ? 2 : 4;
            else if (containsTerm(excerpt, term)) score++;
        }
        return score;
    }

    private static boolean containsTerm(String text, String term) {
        if (!term.matches("[a-z0-9 ]+")) return text.contains(term);
        for (int start = text.indexOf(term); start >= 0; start = text.indexOf(term, start + 1)) {
            int end = start + term.length();
            if ((start == 0 || !asciiWord(text.charAt(start - 1))) &&
                    (end == text.length() || !asciiWord(text.charAt(end)))) return true;
        }
        return false;
    }

    private static boolean asciiWord(char c) { return c >= 'a' && c <= 'z' || c >= '0' && c <= '9'; }

    static List<Integer> supportedRefs(JSONObject card, List<JSONObject> sources) {
        List<Integer> ids = new ArrayList<>();
        JSONArray evidence = card.optJSONArray("evidence");
        if (evidence == null || evidence.length() < 1 || evidence.length() > 2) return ids;
        for (int i = 0; i < evidence.length(); i++) {
            JSONObject citation = evidence.optJSONObject(i);
            if (citation == null) return new ArrayList<>();
            int id = citation.optInt("id");
            String quote = whitespace(citation.optString("quote"));
            if (length(quote) < 10 || length(quote) > 240) return new ArrayList<>();
            id = verifiedSource(id, quote, sources);
            if (id == 0) return new ArrayList<>();
            if (!ids.contains(id)) ids.add(id);
        }
        return ids;
    }

    private static int verifiedSource(int claimed, String quote, List<JSONObject> sources) {
        if (claimed > 0 && claimed <= sources.size() &&
                whitespace(sources.get(claimed - 1).optString("excerpt")).contains(quote)) return claimed;
        int match = 0;
        for (int i = 0; i < sources.size(); i++) {
            if (!whitespace(sources.get(i).optString("excerpt")).contains(quote)) continue;
            if (match != 0) return 0;
            match = i + 1;
        }
        return match;
    }

    static String layoutProblem(JSONObject card) {
        String title = card.optString("title"), takeaway = card.optString("takeaway");
        JSONArray points = card.optJSONArray("points");
        if (!fits(title, 14) || !fits(takeaway, 31) || points == null || points.length() != 2 ||
                !fits(points.optString(0), 26) || !fits(points.optString(1), 26))
            return "缩短题目、结论和两条要点，保留完整句意";
        String summary = comparable(takeaway);
        String first = comparable(points.optString(0)), second = comparable(points.optString(1));
        if (first.equals(second) || summary.equals(first) || summary.equals(second))
            return "两条要点须各提供新信息，勿重述结论";
        return "";
    }

    static boolean repeats(JSONObject card, Set<String> titles, Set<String> takeaways) {
        String title = comparable(card.optString("title"));
        String takeaway = comparable(card.optString("takeaway"));
        return !titles.add(title) || !takeaways.add(takeaway);
    }

    static Set<Integer> usedSources(JSONArray cards) {
        Set<Integer> used = new HashSet<>();
        for (int i = 0; i < cards.length(); i++) {
            JSONArray refs = cards.optJSONObject(i).optJSONArray("refs");
            if (refs == null) continue;
            for (int j = 0; j < refs.length(); j++) used.add(refs.optInt(j));
        }
        return used;
    }

    private static boolean fits(String value, int max) {
        // Latin acronyms and formulas usually take about half the width of a Han glyph.
        int width = value.codePoints().map(codePoint -> codePoint < 0x2e80 ? 1 : 2).sum();
        return !comparable(value).isEmpty() && width <= 2 * max &&
                !value.contains("**") && !value.contains("`") && !value.contains("://");
    }

    private static String whitespace(String value) { return value.replaceAll("[\\s\\p{Z}]+", " ").trim(); }

    private static String comparable(String value) {
        return whitespace(value.toLowerCase(Locale.ROOT).replaceAll("[\\p{P}\\p{S}]+", " "));
    }

    private static int length(String value) { return value.codePointCount(0, value.length()); }
}
