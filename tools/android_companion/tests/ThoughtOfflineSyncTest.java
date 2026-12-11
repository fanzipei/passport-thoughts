package io.github.passportlink.test;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class ThoughtOfflineSyncTest {
    private static SharedPreferences preferences(Map<String, Object> values) {
        return (SharedPreferences) Proxy.newProxyInstance(ThoughtOfflineSyncTest.class.getClassLoader(),
                new Class<?>[] {SharedPreferences.class}, (proxy, method, args) -> {
            if (method.getName().equals("getString")) return values.containsKey(args[0]) ? values.get(args[0]) : args[1];
            if (method.getName().equals("contains")) return values.containsKey(args[0]);
            if (method.getName().equals("edit")) return Proxy.newProxyInstance(ThoughtOfflineSyncTest.class.getClassLoader(),
                    new Class<?>[] {SharedPreferences.Editor.class}, (ignored, edit, arguments) -> {
                if (edit.getName().equals("putString")) { values.put((String) arguments[0], arguments[1]); return ignored; }
                if (edit.getName().equals("remove")) { values.remove(arguments[0]); return ignored; }
                if (edit.getName().equals("commit")) return true;
                if (edit.getName().equals("apply")) return null;
                throw new UnsupportedOperationException(edit.getName());
            });
            throw new UnsupportedOperationException(method.getName());
        });
    }

    private static JSONObject note(String noteId, String itemId) throws Exception {
        return new JSONObject().put("id", noteId).put("checklist_title", "采购").put("checklist",
                new JSONArray().put(new JSONObject().put("id", "other").put("text", "其他"))
                        .put(new JSONObject().put("id", itemId).put("text", "买牛奶")));
    }

    private static JSONObject plain(String noteId) throws Exception {
        return new JSONObject().put("id", noteId).put("summary", "普通闪念");
    }

    private static byte[] packet(long id, byte[] digest, int note, int item, int operation) {
        byte[] packet = new byte[18];
        packet[0] = 'm'; packet[1] = 9;
        for (int i = 0; i < 4; i++) packet[3 + i] = (byte) (id >> (8 * i));
        packet[7] = (byte) note; packet[8] = (byte) item; packet[9] = (byte) operation;
        System.arraycopy(digest, 0, packet, 10, 8);
        return packet;
    }

    private static byte[] packet(long id, byte[] digest) {
        return packet(id, digest, 0, 1, 1);
    }

    public static void main(String[] args) throws Exception {
        Map<String, Object> values = new HashMap<>();
        List<String> applied = new ArrayList<>(), conflicts = new ArrayList<>();
        List<Integer> operations = new ArrayList<>();
        int[] refreshed = {0};
        ThoughtOfflineSync sync = new ThoughtOfflineSync(preferences(values), () -> null,
                (note, item, operation) -> {
                    applied.add(note + "/" + item);
                    operations.add(operation);
                    return 1;
                },
                () -> refreshed[0]++, conflicts::add, () -> false);
        sync.setAvailable(true);
        byte[] oldDigest = {1, 2, 3, 0, 0, 0, 0, 0}, newDigest = {4, 5, 6, 0, 0, 0, 0, 0};
        sync.remember(oldDigest, Arrays.asList(note("old-note", "old-item")));
        sync.committed();
        sync.remember(newDigest, Arrays.asList(note("new-note", "new-item"), plain("plain-note")));
        sync.receive(packet(42, oldDigest));
        assert applied.equals(Arrays.asList("old-note/old-item"));
        sync.receive(packet(42, oldDigest));
        assert applied.size() == 1 : "repeated operation ID applied twice";
        sync.receive(packet(43, newDigest));
        assert applied.equals(Arrays.asList("old-note/old-item", "new-note/new-item"));
        sync.receive(packet(44, new byte[8]));
        assert applied.size() == 2 && conflicts.size() == 1;

        sync.receive(packet(45, newDigest, 1, 0, 4));
        sync.receive(packet(46, newDigest, 1, 0, 5));
        assert applied.equals(Arrays.asList("old-note/old-item", "new-note/new-item",
                "plain-note/plain-note", "plain-note/plain-note"));
        assert operations.equals(Arrays.asList(1, 1, 4, 5));
        sync.receive(packet(45, newDigest, 1, 0, 4));
        assert applied.size() == 4 : "repeated pin operation applied twice";
        sync.receive(packet(47, new byte[8], 1, 0, 4));
        assert applied.size() == 4 && conflicts.size() == 2;
        assert refreshed[0] == 8;
        assert values.containsKey("offline_receipts");
        System.out.println("Offline sync: stable mapping, pin/unpin, duplicate ACK and conflicts PASS");
    }
}
