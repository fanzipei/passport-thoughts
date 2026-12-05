package io.github.passportlink.test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import org.json.JSONArray;
import org.json.JSONObject;

public final class ThoughtReminderTest {
    public static void main(String[] args) throws Exception {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        long now = LocalDateTime.parse("2026-12-02T10:00").atZone(zone).toEpochSecond();
        String text = "明天下午提醒我买米，今天晚上七点提醒我打电话。";
        JSONArray items = new JSONArray()
                .put(new JSONObject().put("at", "2026-12-03T15:00").put("quote", "明天下午提醒我买米"))
                .put(new JSONObject().put("at", "2026-12-02T19:00").put("quote", "今天晚上七点提醒我打电话"))
                .put(new JSONObject().put("at", "2026-12-01T19:00").put("quote", "今天晚上七点提醒我打电话"))
                .put(new JSONObject().put("at", "2026-12-03T09:00").put("quote", "伪造提醒"));
        JSONObject result = new JSONObject().put("alarms", items);
        JSONArray alarms = ThoughtReminder.schedule(result, null, text, zone, now);
        assert alarms.length() == 2;
        assert alarms.getLong(0) == now + 9 * 3600;
        assert alarms.getLong(1) == now + 29 * 3600;
        JSONObject earlier = new JSONObject().put("reminders", alarms);
        JSONObject cancel = new JSONObject().put("reminder_change_quote", "取消提醒");
        assert ThoughtReminder.schedule(cancel, earlier, "取消提醒", zone, now).length() == 0;
        assert ThoughtReminder.schedule(cancel, earlier, "记一下买米", zone, now).length() == 2;
        System.out.println("Reminder time zone, literal evidence, future times, and cancellation: PASS");
    }
}
