package io.github.passportlink.test;

import android.content.SharedPreferences;
import android.os.Handler;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Applies Passport's durable operations before allowing a replacement snapshot. */
final class ThoughtOfflineSync {
    interface Editor { int apply(String noteId, String itemId, int operation); }
    private static final int RECEIPT_LIMIT = 128;
    private final SharedPreferences preferences;
    private final Supplier<PassportLink> activity;
    private final Editor editor;
    private final Runnable changed;
    private final Consumer<String> status;
    private final BooleanSupplier busy;
    private JSONObject mapping, prepared;
    private JSONArray receipts;
    private boolean available, inFlight;

    ThoughtOfflineSync(SharedPreferences preferences, Supplier<PassportLink> activity, Editor editor,
                       Runnable changed, Consumer<String> status, BooleanSupplier busy) {
        this.preferences = preferences;
        this.activity = activity;
        this.editor = editor;
        this.changed = changed;
        this.status = status;
        this.busy = busy;
        try {
            String saved = preferences.getString("offline_mapping", "");
            mapping = saved.isEmpty() ? null : new JSONObject(saved);
        } catch (Exception ignored) { mapping = null; }
        try {
            String saved = preferences.getString("offline_prepared", "");
            prepared = saved.isEmpty() ? null : new JSONObject(saved);
        } catch (Exception ignored) { prepared = null; }
        try { receipts = new JSONArray(preferences.getString("offline_receipts", "[]")); }
        catch (Exception ignored) { receipts = new JSONArray(); }
    }

    boolean hasPending() { return inFlight; }

    void setAvailable(boolean enabled) {
        available = enabled;
        if (!enabled) inFlight = false;
    }

    void remember(byte[] digest, List<JSONObject> notes) {
        // Keep the active snapshot's mapping until the new one is committed. An
        // interrupted transfer must not make subsequent offline edits ambiguous.
        prepared = ThoughtOfflineMap.create(digest, notes);
        preferences.edit().putString("offline_prepared", prepared.toString()).commit();
    }

    void committed() {
        if (prepared == null) return;
        mapping = prepared;
        if (preferences.edit().putString("offline_mapping", mapping.toString())
                .remove("offline_prepared").commit()) prepared = null;
    }

    private Integer receipt(long id) {
        for (int i = receipts.length() - 1; i >= 0; i--) {
            JSONArray row = receipts.optJSONArray(i);
            if (row != null && row.optLong(0) == id) return row.optInt(1);
        }
        return null;
    }

    private boolean rememberReceipt(long id, int result) {
        receipts.put(new JSONArray().put(id).put(result));
        while (receipts.length() > RECEIPT_LIMIT) receipts.remove(0);
        return preferences.edit().putString("offline_receipts", receipts.toString()).commit();
    }

    private void reply(int request, long operation, int result) {
        PassportLink host = activity.get();
        if (host == null || !host.supportsThought()) return;
        byte[] packet = Arrays.copyOf(PassportProtocol.frame('m', request), 8);
        for (int i = 0; i < 4; i++) packet[3 + i] = (byte) (operation >> (8 * i));
        packet[7] = (byte) result;
        host.sendThought(packet);
    }

    void receive(byte[] packet) {
        if (!available || packet.length != 18 || busy.getAsBoolean()) return;
        long id = (packet[3] & 255L) | ((packet[4] & 255L) << 8) |
                ((packet[5] & 255L) << 16) | ((packet[6] & 255L) << 24);
        int note = packet[7] & 255, item = packet[8] & 255, operation = packet[9] & 255;
        if (id == 0 || operation < 1 || operation > 5) return;
        inFlight = true;
        Integer result = receipt(id);
        if (result == null) {
            byte[] digest = Arrays.copyOfRange(packet, 10, 18);
            ThoughtOfflineMap.Target target = ThoughtOfflineMap.find(prepared, digest, note, item);
            if (target == null) target = ThoughtOfflineMap.find(mapping, digest, note, item);
            int applied = target == null ? 2 : editor.apply(target.note, target.item, operation);
            if (applied == 0) return; // Storage was not committed; Passport will retry.
            result = applied;
            if (!rememberReceipt(id, result)) return;
        }
        reply(PassportProtocol.requestId(packet), id, result);
        inFlight = false;
        if (result == 2) status.accept("有离线操作未应用：原闪念已变化，请在手机上核对。");
        changed.run();
    }
}
