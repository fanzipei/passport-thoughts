package io.github.passportlink.test;

import android.os.Handler;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Synchronizes durable thought text; never renders or measures Passport pages. */
final class ThoughtBackupSync {
    interface MappingListener {
        void remember(byte[] digest, List<JSONObject> notes);
        void committed();
    }
    private static final int LIMIT = 250;
    private static final int MAX_RECORD_BYTES = 2126;
    private final Handler main;
    private final Supplier<MainActivity> activity;
    private final Supplier<List<JSONObject>> history;
    private final BooleanSupplier busy, pending;
    private final MappingListener mappings;
    private final Runnable begin = this::begin;
    private final Runnable timeout = this::retry;
    private final Runnable clock = this::syncClock;
    private boolean available, dirty;
    private int id, next, failures;
    private List<Entry> snapshot;

    // The only page payload is UTF-8 text plus basic checklist escapes.
    // Pagination, wrapping, typeface selection and drawing are owned by Passport.
    static String nativeText(JSONObject note) {
        if (note == null) return "";
        JSONArray items = ThoughtChecklist.items(note);
        if (items.length() < 2 && !note.optBoolean("passport_checklist_page"))
            return ThoughtMemory.shortVersion(note);
        StringBuilder plain = new StringBuilder();
        String title = ThoughtChecklist.title(note);
        if (title != null && !title.isEmpty()) plain.append(title);
        for (int i = 0; i < Math.min(items.length(), ThoughtChecklist.PASSPORT_LIMIT); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            if (plain.length() > 0) plain.append('\n');
            if (item.optBoolean("continued")) plain.append("  ");
            else plain.append(item.optBoolean("done") ? "■ " : "□ ");
            plain.append(item.optString("text").replaceAll("\\s+", " "));
        }
        return plain.toString();
    }

    private static final class Entry {
        final byte[] text;
        final byte rows;
        final byte[] alarms;

        Entry(JSONObject note) {
            text = nativeText(note).getBytes(StandardCharsets.UTF_8);
            JSONArray items = ThoughtChecklist.items(note);
            boolean checklist = items.length() > 1 || note.optBoolean("passport_checklist_page");
            int count = checklist ? Math.min(items.length(), ThoughtChecklist.PASSPORT_LIMIT) : 0;
            rows = (byte) ((note.optBoolean("pinned") ? 2 : 1) | count << 2 | (checklist ? 128 : 0));
            JSONArray reminders = note.optJSONArray("reminders");
            ByteBuffer times = ByteBuffer.allocate(4 * ThoughtReminder.LIMIT).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < ThoughtReminder.LIMIT; i++)
                times.putInt(reminders == null ? 0 : (int) reminders.optLong(i));
            alarms = times.array();
        }
    }

    ThoughtBackupSync(Handler main, Supplier<MainActivity> activity, Supplier<List<JSONObject>> history,
                      BooleanSupplier busy, BooleanSupplier pending, MappingListener mappings) {
        this.main = main;
        this.activity = activity;
        this.history = history;
        this.busy = busy;
        this.pending = pending;
        this.mappings = mappings;
    }

    void setAvailable(boolean enabled) {
        if (!enabled) { disconnect(); return; }
        available = true;
        failures = 0;
        syncClock();
        changed();
    }

    void changed() {
        dirty = true;
        if (available && snapshot == null && !pending.getAsBoolean()) schedule(1000);
    }

    void disconnect() {
        available = false;
        failures = 0;
        main.removeCallbacks(clock);
        clearTransfer();
    }

    void syncClock() {
        main.removeCallbacks(clock);
        MainActivity host = activity.get();
        if (!available || host == null || !host.supportsThought()) return;
        ZonedDateTime now = ZonedDateTime.now();
        byte[] packet = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) 't').putShort((short) 0).putInt((int) now.toEpochSecond())
                .putShort((short) (now.getOffset().getTotalSeconds() / 60)).array();
        host.sendThought(packet);
        main.postDelayed(clock, 300000);
    }

    void pauseForAudio() {
        // An intentional pause is not a failed transfer and must not increase backoff.
        if (snapshot != null) retry(false);
    }

    private void clearTransfer() {
        main.removeCallbacks(begin);
        main.removeCallbacks(timeout);
        snapshot = null;
        MainActivity host = activity.get();
        if (host != null) host.clearBackupFrames();
    }

    private void retry() {
        retry(true);
    }

    private void retry(boolean failed) {
        clearTransfer();
        dirty = true;
        if (available) schedule(failed ? PowerPolicy.backupRetryDelay(failures++) : 1000);
    }

    private void schedule(long delay) {
        main.removeCallbacks(begin);
        main.postDelayed(begin, delay);
    }

    private void begin() {
        MainActivity host = activity.get();
        if (!available || !dirty || snapshot != null || host == null || !host.supportsThought()) return;
        if (busy.getAsBoolean() || pending.getAsBoolean()) { schedule(1500); return; }
        List<JSONObject> notes = history.get();
        List<JSONObject> mapped = new ArrayList<>(notes.subList(0, Math.min(LIMIT, notes.size())));
        snapshot = new ArrayList<>();
        MessageDigest hash;
        try { hash = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        hash.update((byte) 14);
        for (JSONObject note : mapped) {
            Entry entry = new Entry(note);
            snapshot.add(entry);
            hash.update(entry.rows);
            hash.update((byte) entry.text.length);
            hash.update((byte) (entry.text.length >> 8));
            hash.update(entry.text);
            hash.update(entry.alarms);
        }
        id = (id + 1) & 0xffff;
        next = 0;
        dirty = false;
        byte[] digest = hash.digest();
        mappings.remember(Arrays.copyOf(digest, 8), mapped);
        byte[] packet = Arrays.copyOf(PassportProtocol.frame('j', id), 12);
        packet[3] = (byte) snapshot.size();
        System.arraycopy(digest, 0, packet, 4, 8);
        host.sendThought(packet);
        deadline();
    }

    void receive(byte[] packet) {
        if (packet.length != 4 || snapshot == null || PassportProtocol.requestId(packet) != id) return;
        int index = packet[3] & 255;
        if (index == 255) {
            mappings.committed();
            clearTransfer();
            failures = 0;
            if (dirty && !pending.getAsBoolean()) schedule(1000);
            return;
        }
        if (index == 252) { // Passport has operations that must be applied first.
            clearTransfer();
            dirty = true;
            schedule(1000);
            return;
        }
        MainActivity host = activity.get();
        if (index != next || index >= snapshot.size() || host == null || !host.supportsThought() || busy.getAsBoolean()) {
            retry();
            return;
        }
        next++;
        Entry entry = snapshot.get(index);
        int header = 4 + entry.alarms.length;
        if (header + entry.text.length > MAX_RECORD_BYTES) { retry(); return; }
        byte[] data = new byte[header + entry.text.length];
        data[0] = entry.rows;
        data[1] = 6;
        data[2] = (byte) entry.text.length;
        data[3] = (byte) (entry.text.length >> 8);
        System.arraycopy(entry.alarms, 0, data, 4, entry.alarms.length);
        System.arraycopy(entry.text, 0, data, header, entry.text.length);

        int chunk = host.thoughtMtu() - 9;
        if (chunk <= 0) { retry(); return; }
        for (int offset = 0; offset < data.length; offset += chunk) {
            int count = Math.min(chunk, data.length - offset);
            byte[] frame = Arrays.copyOf(PassportProtocol.frame('k', id), count + 6);
            frame[3] = (byte) index;
            frame[4] = (byte) offset;
            frame[5] = (byte) (offset >> 8);
            System.arraycopy(data, offset, frame, 6, count);
            host.sendThought(frame);
        }
        host.sendThought(new byte[] {'l', (byte) id, (byte) (id >> 8), (byte) index,
                (byte) data.length, (byte) (data.length >> 8)});
        deadline();
    }

    private void deadline() {
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, 15000);
    }
}
