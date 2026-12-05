package io.github.passportlink.test;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class StudyQualityTest {
    private static final String EXCERPT = "Jev returns a decision constrained to the declared options.";

    public static void main(String[] files) throws Exception {
        JSONObject paper = new JSONObject().put("title", "Jev decision model").put("excerpt", EXCERPT);
        JSONObject unrelated = new JSONObject().put("title", "University writing feedback").put("excerpt", "Public governance");
        List<JSONObject> results = StudyQuality.shortlist(Arrays.asList(unrelated, paper), new JSONArray().put("Jev"));
        assert results.size() == 1 && results.get(0) == paper;
        assert StudyQuality.shortlist(Arrays.asList(unrelated), new JSONArray().put("RSI")).isEmpty();

        JSONObject card = new JSONObject().put("title", "约束选择").put("takeaway", "Jev 从声明的选项中选择")
                .put("points", new JSONArray().put("业务代码声明选项").put("结果可直接交给后续分支"))
                .put("refs", new JSONArray().put(2))
                .put("evidence", new JSONArray().put(new JSONObject().put("id", 1).put("quote", EXCERPT)));
        assert StudyQuality.layoutProblem(card).isEmpty();
        assert StudyQuality.supportedRefs(card, Arrays.asList(paper, unrelated)).equals(Arrays.asList(1));
        assert StudyQuality.supportedRefs(card, Arrays.asList(unrelated, paper)).equals(Arrays.asList(2));
        assert StudyQuality.supportedRefs(card, Arrays.asList(unrelated)).isEmpty();
        assert StudyQuality.supportedRefs(card, Arrays.asList(unrelated, paper, paper)).isEmpty();
        JSONObject unsupported = new JSONObject(card.toString());
        unsupported.remove("evidence");
        assert StudyQuality.supportedRefs(unsupported, Arrays.asList(paper)).isEmpty();

        Set<String> titles = new HashSet<>(), takeaways = new HashSet<>();
        assert !StudyQuality.repeats(card, titles, takeaways);
        JSONObject duplicate = new JSONObject(card.toString()).put("title", "不同标题");
        assert StudyQuality.repeats(duplicate, titles, takeaways);
        duplicate.put("takeaway", "业务代码声明选项");
        assert !StudyQuality.layoutProblem(duplicate).isEmpty();
        duplicate.put("takeaway", "完整的句意必须在限宽内，否则不能悄悄截断一个长句再交付给读者，让逻辑缺一半");
        assert !StudyQuality.layoutProblem(duplicate).isEmpty();
        System.out.println("Study content quality regressions: PASS");

        for (String file : files) {
            JSONObject example = new JSONObject(new String(Files.readAllBytes(Paths.get(file)), StandardCharsets.UTF_8));
            JSONArray input = example.getJSONArray("sources");
            List<JSONObject> sources = new ArrayList<>();
            for (int i = 0; i < input.length(); i++) sources.add(input.getJSONObject(i));
            JSONArray deck = example.getJSONObject("result").getJSONArray("cards");
            assert deck.length() >= 4 && deck.length() <= 6 : file;
            titles.clear();
            takeaways.clear();
            Set<Integer> seen = new HashSet<>();
            for (int i = 0; i < deck.length(); i++) {
                JSONObject page = deck.getJSONObject(i);
                String problem = StudyQuality.layoutProblem(page);
                assert problem.isEmpty() : file + " page " + (i + 1) + ": " + problem;
                assert !StudyQuality.repeats(page, titles, takeaways) : file + " page " + (i + 1);
                List<Integer> ids = StudyQuality.supportedRefs(page, sources);
                assert !ids.isEmpty() : file + " page " + (i + 1) + ": no matching evidence";
                seen.addAll(ids);
            }
            assert seen.size() >= 2 : file + ": insufficient source variety";
            System.out.println(Paths.get(file).getFileName() + ": " + deck.length() + " cards, " + seen.size() + " cited sources");
        }
    }
}
