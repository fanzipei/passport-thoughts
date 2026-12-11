package io.github.passportlink.test;

import org.json.JSONArray;
import org.json.JSONObject;
import java.security.MessageDigest;
import java.util.List;

/** UUID targets captured from the exact text snapshot stored by Passport. */
final class ThoughtOfflineMap {
    static final class Target {
        final String note, item;
        Target(String note, String item) { this.note = note; this.item = item; }
    }

    private ThoughtOfflineMap() {}

    static String hex(byte[] digest) {
        StringBuilder out = new StringBuilder();
        for (byte value : digest) out.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return out.toString();
    }

    static JSONObject create(byte[] digest, List<JSONObject> notes) {
        JSONObject mapping = new JSONObject();
        try {
            mapping.put("digest", hex(digest)).put("notes", new JSONObject());
            for (int index = 0; index < notes.size(); index++) {
                JSONObject note = notes.get(index);
                String noteId = note.optString("id");
                if (noteId.isEmpty()) continue;
                JSONArray items = ThoughtChecklist.items(note);
                boolean checklist = items.length() > 1 || note.optBoolean("passport_checklist_page");
                int count = checklist ? Math.min(items.length(), ThoughtChecklist.PASSPORT_LIMIT) : 0;
                JSONArray ids = new JSONArray();
                for (int item = 0; item < count; item++) {
                    JSONObject row = items.optJSONObject(item);
                    ids.put(row == null ? "" : row.optString("id"));
                }
                // Note-level operations use slot zero; its stable note UUID is
                // never interpreted as a checklist item by the pin editor.
                if (!checklist) ids.put(noteId);
                mapping.getJSONObject("notes").put(Integer.toString(index),
                        new JSONObject().put("id", noteId).put("items", ids));
            }
        } catch (org.json.JSONException e) { throw new IllegalStateException(e); }
        return mapping;
    }

    static Target find(JSONObject mapping, byte[] digest, int noteIndex, int itemIndex) {
        if (mapping == null || noteIndex < 0 || noteIndex >= 250 || itemIndex < 0 || itemIndex >= 8) return null;
        String expected = mapping.optString("digest");
        if (!MessageDigest.isEqual(expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                hex(digest).getBytes(java.nio.charset.StandardCharsets.US_ASCII))) return null;
        JSONObject notes = mapping.optJSONObject("notes");
        JSONObject note = notes == null ? null : notes.optJSONObject(Integer.toString(noteIndex));
        if (note == null || note.optString("id").isEmpty()) return null;
        JSONArray items = note.optJSONArray("items");
        String item = items == null ? "" : items.optString(itemIndex);
        return item.isEmpty() ? null : new Target(note.optString("id"), item);
    }
}
