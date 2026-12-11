package io.github.passportlink.test;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Arrays;

public final class ThoughtBackupSyncTest {
    public static void main(String[] args) throws Exception {
        JSONObject ordinary = new JSONObject().put("id", "ordinary-note")
                .put("summary", "一条普通闪念。").put("body", "完整内容");
        assert ThoughtBackupSync.nativeText(ordinary).equals("一条普通闪念。");
        JSONArray items = new JSONArray()
                .put(new JSONObject().put("id", "item-a").put("text", "买牛奶"))
                .put(new JSONObject().put("id", "item-b").put("text", "已完成事项").put("done", true))
                .put(new JSONObject().put("id", "item-c").put("text", "续行内容").put("continued", true));
        JSONObject checklist = new JSONObject().put("id", "note-a").put("summary", "背景").put("checklist_title", "采购")
                .put("checklist", items);
        assert ThoughtBackupSync.nativeText(checklist).equals("采购：\n□ 买牛奶\n■ 已完成事项\n  续行内容");
        byte[] metadata = ThoughtSession.checklistMetadata(items, 3, 0);
        assert metadata.length == 3;
        assert metadata[0] == 2 && metadata[1] == 0 && metadata[2] == 4;

        byte[] digest = {1, 2, 3, 4, 5, 6, 7, 8};
        JSONObject mapping = ThoughtOfflineMap.create(digest, Arrays.asList(ordinary, checklist));
        ThoughtOfflineMap.Target target = ThoughtOfflineMap.find(mapping, digest, 1, 2);
        assert target != null && target.note.equals("note-a") && target.item.equals("item-c");
        target = ThoughtOfflineMap.find(mapping, digest, 0, 0);
        assert target != null && target.note.equals("ordinary-note") && target.item.equals("ordinary-note");
        assert ThoughtOfflineMap.find(mapping, new byte[8], 1, 2) == null;
        items.remove(1);
        target = ThoughtOfflineMap.find(mapping, digest, 1, 2);
        assert target != null && target.item.equals("item-c");
        assert ThoughtOfflineMap.find(new JSONObject(), digest, 1, 2) == null;
        System.out.println("Thought backup text, stable UUID mapping and item metadata: PASS");
    }
}
