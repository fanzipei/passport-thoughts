package io.github.passportlink.test;

import org.json.JSONArray;
import org.json.JSONObject;

public final class ThoughtBackupSyncTest {
    public static void main(String[] args) throws Exception {
        JSONObject ordinary = new JSONObject().put("summary", "一条普通闪念。").put("body", "完整内容");
        assert ThoughtBackupSync.nativeText(ordinary).equals("一条普通闪念。");
        JSONArray items = new JSONArray()
                .put(new JSONObject().put("text", "买牛奶"))
                .put(new JSONObject().put("text", "已完成事项").put("done", true))
                .put(new JSONObject().put("text", "续行内容").put("continued", true));
        JSONObject checklist = new JSONObject().put("summary", "背景").put("checklist_title", "采购")
                .put("checklist", items);
        assert ThoughtBackupSync.nativeText(checklist).equals("采购：\n□ 买牛奶\n■ 已完成事项\n  续行内容");
        byte[] metadata = ThoughtSession.checklistMetadata(items, 3, 0);
        assert metadata.length == 3;
        assert metadata[0] == 2 && metadata[1] == 0 && metadata[2] == 4;
        System.out.println("Thought backup plain text and item metadata: PASS");
    }
}
