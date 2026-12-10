package io.github.passportlink.test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

public final class ThoughtBackupSyncTest {
    private static String entryText(JSONObject note) throws Exception {
        Class<?> type = Class.forName("io.github.passportlink.test.ThoughtBackupSync$Entry");
        Constructor<?> constructor = type.getDeclaredConstructor(JSONObject.class, boolean.class, boolean.class, int.class);
        constructor.setAccessible(true);
        Object entry = constructor.newInstance(note, true, true, StudyPages.DEFAULT_THOUGHT_SIZE);
        Field text = type.getDeclaredField("text");
        text.setAccessible(true);
        return new String((byte[]) text.get(entry), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        JSONObject ordinary = new JSONObject().put("summary", "一条普通闪念。").put("body", "完整内容");
        assert entryText(ordinary).equals("一条普通闪念。");
        JSONArray items = new JSONArray()
                .put(new JSONObject().put("text", "买牛奶"))
                .put(new JSONObject().put("text", "已完成事项").put("done", true))
                .put(new JSONObject().put("text", "续行内容").put("continued", true));
        JSONObject checklist = new JSONObject().put("summary", "背景").put("checklist_title", "采购")
                .put("checklist", items);
        assert entryText(checklist).equals("采购：\n□ 买牛奶\n■ 已完成事项\n  续行内容");
        byte[] metadata = StudySession.checklistMetadata(items, 3, 32);
        assert metadata.length == 3;
        assert metadata[0] == 2 && metadata[1] == 32 && metadata[2] == 4;
        System.out.println("Thought backup native plain text and item metadata: PASS");
    }
}
