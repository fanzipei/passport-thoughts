package io.github.passportlink.test;

import org.json.JSONArray;
import org.json.JSONObject;

public final class ThoughtMemoryTest {
    public static void main(String[] args) throws Exception {
        JSONObject first = ThoughtMemory.raw("周一给仓库换扫码工具，先问夜班。").put("id", "old");
        JSONObject latest = ThoughtMemory.raw("预约眼科复诊").put("id", "recent").put("updated", Long.MAX_VALUE);
        JSONArray history = new JSONArray().put(first).put(latest);
        assert ThoughtMemory.ordered(history).get(0) == latest;
        first.put("pinned", true);
        assert ThoughtMemory.ordered(history).get(0) == first;
        String followup = "仓库换扫码工具的事，夜班说可以先试两台。";
        JSONObject plan = new JSONObject().put("same_item", true).put("target_id", "old")
                .put("old_quote", "仓库换扫码工具").put("new_quote", "仓库换扫码工具");
        assert ThoughtMemory.candidate(history, plan, followup) == first;
        assert ThoughtMemory.candidate(history, plan, "仓库的窗户漏水") == null;
        assert ThoughtMemory.candidate(history, plan.put("old_quote", "旧卡没有这句话"), followup) == null;
        assert ThoughtMemory.candidate(history, plan.put("same_item", false), followup) == null;
        first.put("checklist_title", "Passport待办");
        JSONObject shortPlan = new JSONObject().put("same_item", true).put("target_id", "old")
                .put("old_quote", "Passport").put("new_quote", "Passport");
        assert ThoughtMemory.candidate(history, shortPlan, "Passport待办再加一项") == first;
        assert ThoughtMemory.candidate(history, shortPlan, "预约眼科") == null;
        JSONObject vague = new JSONObject(shortPlan.toString()).put("new_quote", "给那个清单加一条");
        assert ThoughtMemory.candidate(history, vague, "给那个清单加一条") == null;
        vague.put("new_quote", "给那个清单加一条，改善排版");
        assert ThoughtMemory.candidate(history, vague, "给那个清单加一条，改善排版") == null;
        JSONObject namedReference = new JSONObject(shortPlan.toString()).put("new_quote", "护照硬件那个清单");
        assert ThoughtMemory.candidate(history, namedReference, "护照硬件那个清单") == first;
        JSONObject suffixed = new JSONObject(shortPlan.toString()).put("old_quote", "Passport待办清单");
        assert ThoughtMemory.candidate(history, suffixed, "Passport待办再加一项") == first;
        JSONObject unanchored = new JSONObject(shortPlan.toString()).put("old_quote", "旧卡没有这个主题");
        assert ThoughtMemory.candidate(history, unanchored, "Passport待办再加一项") == null;
        first.put("pinned", false).put("updated", 0);
        for (int i = 0; i < 30; i++) history.put(ThoughtMemory.raw("去图书馆还书" + i));
        assert ThoughtMemory.retrieve(history, followup).get(0) == first;
        JSONObject checklistOnly = ThoughtMemory.raw("没有正文关键词").put("id", "checklist-only")
                .put("checklist_title", "花园维护")
                .put("checklist", new JSONArray().put(new JSONObject().put("id", "water").put("text", "给月季浇水")));
        history.put(checklistOnly);
        assert ThoughtMemory.retrieve(history, "月季浇水").get(0) == checklistOnly;
        assert ThoughtMemory.retrieve(history, "那个清单再加一项").contains(checklistOnly);
        assert ThoughtMemory.limit("想法💡很短", 3).equals("想法💡");
        assert !first.has("title");
        first.put("title", "旧标题").put("pinned", true).put("sources", new JSONArray().put(new JSONObject().put("id", 3)));
        assert ThoughtMemory.shortVersion(first).contains("换扫码工具");
        JSONObject edited = ThoughtMemory.edited(first, " 检查 GitHub Actions\n并更新配置 ", "");
        assert edited.getString("id").equals("old");
        assert edited.getBoolean("pinned");
        assert edited.getJSONArray("entries").getString(0).contains("夜班");
        assert edited.getJSONArray("sources").getJSONObject(0).getInt("id") == 3;
        assert !edited.has("title");
        assert edited.getString("body").equals("检查 GitHub Actions\n并更新配置");
        assert edited.getString("summary").equals("检查 GitHub Actions 并更新配置");
        assert ThoughtMemory.edited(first, "完整内容", "简短内容").getString("summary").equals("简短内容");
        assert ThoughtMemory.edited(first, " ", "") == null;
        assert ThoughtMemory.sameRevision(first, new JSONObject(first.toString()));
        assert !ThoughtMemory.sameRevision(edited, first);
        assert !ThoughtMemory.sameRevision(null, first);
        JSONObject research = new JSONObject().put("search_query", "GitHub Actions 重试机制");
        assert ThoughtMemory.publicSearchQuery(research, "明天下午提醒我检查流水线").isEmpty();
        research.put("research_needed", true);
        assert ThoughtMemory.publicSearchQuery(research, "找资料确认 GitHub Actions 的重试机制")
                .equals("GitHub Actions 重试机制");
        assert ThoughtMemory.publicSearchQuery(research, "GitHub Actions 重试机制").isEmpty();
        research.put("search_query", "手机号 123456789");
        assert ThoughtMemory.publicSearchQuery(research, "请调研").isEmpty();
        JSONObject shopping = ThoughtMemory.raw("买米和加棉签").put("id", "shop");
        JSONArray suggestions = new JSONArray()
                .put(new JSONObject().put("quote", "买米").put("text", "买米"))
                .put(new JSONObject().put("quote", "加棉签").put("text", "加棉签"))
                .put(new JSONObject().put("quote", "买苹果").put("text", "买苹果"));
        JSONArray tasks = ThoughtChecklist.merge(null, suggestions, "买米和加棉签");
        assert tasks.length() == 2;
        tasks.getJSONObject(0).put("done", true);
        shopping.put("checklist", tasks);
        assert ThoughtChecklist.merge(shopping, suggestions, "买米").getJSONObject(0).getBoolean("done");
        String riceId = tasks.getJSONObject(0).getString("id");
        JSONArray paraphrase = new JSONArray().put(new JSONObject().put("quote", "买米")
                .put("text", "采购煮饭用的大米").put("existing_id", riceId));
        JSONArray reconciled = ThoughtChecklist.merge(shopping, paraphrase, "买米");
        assert reconciled.length() == 2;
        assert reconciled.getJSONObject(0).getString("id").equals(riceId);
        assert reconciled.getJSONObject(0).getBoolean("done");
        paraphrase.getJSONObject(0).put("existing_id", "unknown").put("text", "买鸡蛋");
        assert ThoughtChecklist.merge(shopping, paraphrase, "买米").length() == 3;
        shopping.put("summary", "周六去超市买米");
        assert ThoughtChecklist.title(shopping).equals("周六待办：");
        shopping.put("checklist_title", "采购：");
        assert ThoughtChecklist.title(shopping).equals("采购：");
        JSONObject saturday = ThoughtMemory.raw("周六采购").put("id", "saturday").put("updated", Long.MAX_VALUE)
                .put("checklist_title", "周六待办")
                .put("checklist", new JSONArray().put(new JSONObject().put("id", "rice").put("text", "购买大米")));
        JSONObject sunday = ThoughtMemory.raw("周日采购").put("id", "sunday")
                .put("checklist", new JSONArray().put(new JSONObject().put("id", "other-rice").put("text", "买大米")));
        JSONArray dated = new JSONArray().put(saturday).put(sunday);
        ThoughtChecklist.Catalog catalog = new ThoughtChecklist.Catalog(dated, "买米那项我办妥了");
        JSONArray options = catalog.batch(0);
        assert catalog.size() == 2;
        assert options.getJSONObject(0).getString("title").equals("周六待办：");
        assert options.getJSONObject(1).getString("text").equals("买大米");
        assert new ThoughtChecklist.Catalog(dated, "星期六煮饭用的粮食买回来了").size() == 1;
        assert new ThoughtChecklist.Catalog(dated, "星期天的米粮还没到手").batch(0)
                .getJSONObject(0).getString("title").equals("周日待办：");
        JSONObject semantic = new JSONObject().put("checklist_action", "reopen").put("checklist_match", "unique")
                .put("checklist_ref", options.getJSONObject(0).getInt("ref"));
        ThoughtChecklist.Edit edit = catalog.resolve(semantic, 0, ThoughtChecklist.REOPEN);
        assert edit.noteId.equals("saturday") && edit.itemId.equals("rice") && edit.operation == ThoughtChecklist.REOPEN;
        assert catalog.resolve(semantic, 1, ThoughtChecklist.REOPEN) == null;
        assert catalog.resolve(semantic.put("checklist_match", "ambiguous"), 0, ThoughtChecklist.REOPEN) == null;
        assert catalog.resolve(semantic.put("checklist_match", "unique").put("checklist_ref", 99),
                0, ThoughtChecklist.REOPEN) == null;
        assert ThoughtChecklist.operation(semantic.put("checklist_action", "none")) == 0;
        assert ThoughtChecklist.operation(semantic.put("checklist_action", "unknown")) == -1;
        JSONObject display = ThoughtMemory.raw("周六采购清单").put("checklist_title", "周六待办")
                .put("checklist", new JSONArray().put(new JSONObject().put("text", "买大米"))
                        .put(new JSONObject().put("text", "买棉签"))
                        .put(new JSONObject().put("text", "买苹果")));
        assert ThoughtChecklist.phoneItems(display).length() == 3;
        JSONObject single = new JSONObject().put("checklist", new JSONArray()
                .put(new JSONObject().put("id", "milk").put("text", "买牛奶").put("done", true)));
        assert ThoughtChecklist.phoneItems(single).length() == 0;
        assert ThoughtChecklist.phoneBody(single).equals("买牛奶");
        assert ThoughtChecklist.phoneText(single, false).equals("买牛奶");
        assert ThoughtChecklist.phoneText(single, true).equals("买牛奶");
        JSONObject idea = new JSONObject().put("summary", "改进识别逻辑，减少误判。")
                .put("body", "目前太多内容被识别为待办，需要优化识别策略。");
        assert ThoughtChecklist.phoneText(idea, true).equals(idea.getString("body"));
        idea.put("checklist", new JSONArray().put(new JSONObject().put("text", "优化待办识别逻辑")));
        assert ThoughtChecklist.phoneText(idea, false).equals(idea.getString("summary"));
        assert ThoughtChecklist.phoneText(idea, true).equals(idea.getString("body"));
        assert ThoughtChecklist.items(idea).length() == 1;
        idea.remove("checklist");
        idea.remove("body");
        assert ThoughtChecklist.phoneText(idea, true).equals(idea.getString("summary"));
        assert ThoughtChecklist.items(single).getJSONObject(0).getBoolean("done");
        JSONObject updated = ThoughtMemory.editTasks(single, new JSONArray()
                .put(new JSONObject().put("id", "milk").put("text", "买酸奶").put("done", false)));
        assert ThoughtChecklist.phoneBody(updated).equals("买酸奶");
        assert ThoughtMemory.shortVersion(updated).equals("买酸奶");
        assert !ThoughtChecklist.items(updated).getJSONObject(0).getBoolean("done");
        assert ThoughtChecklist.items(updated).getJSONObject(0).getString("id").equals("milk");
        assert ThoughtMemory.editTasks(updated, new JSONArray()) == null;
        assert ThoughtChecklist.items(single).getJSONObject(0).getBoolean("done");
        JSONObject revision = ThoughtMemory.editBody(idea, "改写后的正文");
        assert ThoughtMemory.shortVersion(revision).equals("改写后的正文");
        assert !ThoughtMemory.sameRevision(revision, idea);
        assert ThoughtMemory.localSummary("这是一条非常长的测试记录，需要在手机离线时依然能够生成可用的短摘要，保留编辑后的正文，不能继续使用旧内容。").endsWith("…");
        single.put("body", "回家路上买牛奶。");
        assert ThoughtChecklist.phoneBody(single).equals("回家路上买牛奶。");
        ThoughtChecklist.items(single).put(new JSONObject().put("text", "买面包"));
        assert ThoughtChecklist.phoneItems(single).length() == 2;
        JSONObject listEdit = ThoughtMemory.editTasks(single, ThoughtChecklist.items(single));
        assert ThoughtChecklist.phoneText(listEdit, false).equals("买牛奶、买面包");
        assert ThoughtChecklist.phoneText(listEdit, true).equals(ThoughtChecklist.title(listEdit));
        assert ThoughtChecklist.items(listEdit).getJSONObject(0).getBoolean("done");
        listEdit.put("body", "回家路上");
        ThoughtChecklist.items(listEdit).remove(0);
        ThoughtMemory.refreshTaskSummary(listEdit);
        assert ThoughtChecklist.phoneText(listEdit, false).equals("买面包");
        assert ThoughtChecklist.phoneText(listEdit, true).equals("买面包\n回家路上");
        display.put("body", "周六采购待办：\n\n买大米\n买棉签\n买苹果");
        assert ThoughtChecklist.detailBody(display).isEmpty();
        display.put("body", "要带购物袋。\n\n周六采购待办：\n1、买大米\n2、买棉签\n3、买苹果\n\n门店八点开门。");
        assert ThoughtChecklist.detailBody(display).equals("要带购物袋。\n\n门店八点开门。");
        display.put("body", "买大米、买棉签、买苹果。");
        assert ThoughtChecklist.detailBody(display).isEmpty();
        assert ThoughtChecklist.detailBody(ThoughtMemory.raw("普通闪念正文。")).equals("普通闪念正文。");
        display.put("body", "Passport改进待办：\n1、解决PASSPORT闪屏问题；");
        assert ThoughtChecklist.detailBody(display).isEmpty();
        System.out.println("Thought matching, pin ordering, Unicode limit, and edit revisions: PASS");
    }
}
