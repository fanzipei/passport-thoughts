package io.github.passportlink.test;

import org.json.JSONArray;
import org.json.JSONObject;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.TreeSet;

final class ThoughtReminder {
    static final int LIMIT = 3;

    private ThoughtReminder() {}

    static JSONArray schedule(JSONObject result, JSONObject previous, String transcript, ZoneId zone, long now) {
        TreeSet<Long> times = new TreeSet<>();
        JSONArray saved = previous == null ? null : previous.optJSONArray("reminders");
        String change = result.optString("reminder_change_quote").trim();
        boolean replace = !change.isEmpty() && transcript.contains(change) && change.toLowerCase(Locale.ROOT)
                .matches("(?s).*(取消|不再|不用提醒|不要提醒|改到|改为|改成|调整到|推迟|提前|reschedule|cancel|postpone).*");
        if (!replace) {
            for (int i = 0; saved != null && i < saved.length(); i++) {
                long epoch = saved.optLong(i);
                if (epoch > now && epoch <= 0xffffffffL) times.add(epoch);
            }
        }
        JSONArray additions = result.optJSONArray("alarms");
        for (int i = 0; additions != null && i < additions.length(); i++) {
            JSONObject item = additions.optJSONObject(i);
            if (item == null) continue;
            String quote = item.optString("quote").trim(), at = item.optString("at").trim();
            if (quote.length() < 2 || !transcript.contains(quote) || !at.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}"))
                continue;
            try {
                LocalDateTime local = LocalDateTime.parse(at);
                if (zone.getRules().getValidOffsets(local).isEmpty()) continue;
                long epoch = local.atZone(zone).toEpochSecond();
                if (epoch > now && epoch <= 0xffffffffL) times.add(epoch);
            } catch (DateTimeParseException ignored) {}
        }
        JSONArray reminders = new JSONArray();
        for (Long epoch : times) {
            reminders.put(epoch);
            if (reminders.length() == LIMIT) break;
        }
        return reminders;
    }
}
