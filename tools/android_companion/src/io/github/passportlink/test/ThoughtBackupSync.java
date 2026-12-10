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

final class ThoughtBackupSync {
    private static final int LIMIT = 250;
    private static final int MAX_RECORD_BYTES = 2126;
    private final Handler main;
    private final Supplier<MainActivity> activity;
    private final Supplier<List<JSONObject>> history;
    private final BooleanSupplier busy;
    private final Runnable begin = this::begin;
    private final Runnable timeout = this::retry;
    private final Runnable clock = this::syncClock;
    private boolean available, dirty, grayscale, expanded, enhanced;
    private int fontSize;
    private int id, next, failures;
    private List<Entry> snapshot;

    private static final class Entry {
        final String summary;
        final byte[] text;
        final byte rows;
        final byte[] alarms;
        final JSONArray items;
        final String title;
        final int fontSize;

        Entry(JSONObject note, boolean expanded, boolean enhanced, int fontSize) throws org.json.JSONException {
            JSONArray tasks = ThoughtChecklist.items(note);
            items = expanded && (tasks.length() > 1 || note.optBoolean("passport_checklist_page")) ?
                    new JSONArray(tasks.toString()) : new JSONArray();
            title = enhanced && items.length() > 0 ? ThoughtChecklist.title(note) : null;
            StringBuilder plain = new StringBuilder();
            if (enhanced && items.length() > 0) {
                if (title != null && !title.isEmpty()) plain.append(title);
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    if (item == null) continue;
                    if (plain.length() > 0) plain.append('\n');
                    if (item.optBoolean("continued")) plain.append("  ");
                    else plain.append(item.optBoolean("done") ? "■ " : "□ ");
                    plain.append(item.optString("text").replaceAll("\\s+", " "));
                }
                summary = plain.toString();
            } else summary = ThoughtMemory.shortVersion(note);
            text = summary.getBytes(StandardCharsets.UTF_8);
            this.fontSize = enhanced ? fontSize : StudyPages.DEFAULT_THOUGHT_SIZE;
            rows = (byte) ((note.optBoolean("pinned") ? 2 : 1) |
                    Math.min(items.length(), ThoughtChecklist.PASSPORT_LIMIT) << 2 | (title == null ? 0 : 128));
            JSONArray reminders = note.optJSONArray("reminders");
            ByteBuffer times = ByteBuffer.allocate(4 * ThoughtReminder.LIMIT).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < ThoughtReminder.LIMIT; i++)
                times.putInt(reminders == null ? 0 : (int) reminders.optLong(i));
            alarms = times.array();
        }
    }

    private static byte[] deflate(byte[] pixels) {
        java.util.zip.Deflater compressor = new java.util.zip.Deflater(java.util.zip.Deflater.BEST_COMPRESSION);
        try {
            compressor.setInput(pixels);
            compressor.finish();
            byte[] output = new byte[MAX_RECORD_BYTES + 1];
            int size = compressor.deflate(output);
            return compressor.finished() ? Arrays.copyOf(output, size) : output;
        } finally {
            compressor.end();
        }
    }

    ThoughtBackupSync(Handler main, Supplier<MainActivity> activity, Supplier<List<JSONObject>> history,
                      BooleanSupplier busy) {
        this.main = main;
        this.activity = activity;
        this.history = history;
        this.busy = busy;
    }

    void setAvailable(boolean enabled, boolean grayscale, boolean expanded, boolean enhanced, int size) {
        if (!enabled) { disconnect(); return; }
        available = true;
        failures = 0;
        this.grayscale = grayscale;
        this.expanded = expanded;
        this.enhanced = enhanced;
        this.fontSize = size;
        syncClock();
        changed();
    }

    void setSize(int size) {
        fontSize = size;
        changed();
    }

    void changed() {
        dirty = true;
        if (available && snapshot == null) schedule(1000);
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
        if (!available || host == null || !host.supportsStudy()) return;
        ZonedDateTime now = ZonedDateTime.now();
        byte[] packet = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) 't').putShort((short) 0).putInt((int) now.toEpochSecond())
                .putShort((short) (now.getOffset().getTotalSeconds() / 60)).array();
        host.sendStudy(packet);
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
        if (!available || !dirty || snapshot != null || host == null || !host.supportsStudy()) return;
        if (busy.getAsBoolean()) { schedule(1500); return; }
        List<JSONObject> notes = history.get();
        if (expanded) notes = StudyPages.thoughtPages(notes, enhanced ? fontSize : StudyPages.DEFAULT_THOUGHT_SIZE);
        snapshot = new ArrayList<>();
        MessageDigest hash;
        try { hash = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        // Increment the format byte when the backing text or raster format changes.
        hash.update((byte) (enhanced ? 13 : expanded ? 5 : grayscale ? 4 : 3));
        if (enhanced) hash.update((byte) fontSize);
        for (int i = 0; i < Math.min(LIMIT, notes.size()); i++) {
            Entry entry;
            try { entry = new Entry(notes.get(i), expanded, enhanced, fontSize); }
            catch (org.json.JSONException e) { clearTransfer(); return; }
            snapshot.add(entry);
            hash.update(entry.rows);
            hash.update((byte) entry.text.length);
            hash.update((byte) (entry.text.length >> 8));
            hash.update(entry.text);
            hash.update(entry.alarms);
            if (expanded) hash.update(entry.items.toString().getBytes(StandardCharsets.UTF_8));
            if (entry.title != null) hash.update(entry.title.getBytes(StandardCharsets.UTF_8));
        }
        id = (id + 1) & 0xffff;
        next = 0;
        dirty = false;
        byte[] packet = Arrays.copyOf(PassportProtocol.frame('j', id), 12);
        packet[3] = (byte) snapshot.size();
        System.arraycopy(hash.digest(), 0, packet, 4, 8);
        host.sendStudy(packet);
        deadline();
    }

    void receive(byte[] packet) {
        if (packet.length != 4 || snapshot == null || PassportProtocol.requestId(packet) != id) return;
        int index = packet[3] & 255;
        if (index == 255) {
            clearTransfer();
            failures = 0;
            if (dirty) schedule(1000);
            return;
        }
        MainActivity host = activity.get();
        if (index != next || index >= snapshot.size() || host == null || !host.supportsStudy() || busy.getAsBoolean()) {
            retry();
            return;
        }
        next++;
        Entry entry = snapshot.get(index);
        int header = 4 + entry.alarms.length;
        int budget = MAX_RECORD_BYTES - header - entry.text.length;
        int format = 6;
        byte[] picture = new byte[0];
        if (!enhanced) {
            byte[] pixels = StudyPages.thought(entry.summary, entry.items, entry.title, entry.fontSize, grayscale);
            format = grayscale ? 3 : 1;
            if (expanded && grayscale) {
                format = 4;
                picture = deflate(pixels);
            } else picture = StudySession.pack(pixels);
            if (picture.length > budget) {
                byte[] monochrome = StudyPages.thought(
                        entry.summary, entry.items, entry.title, entry.fontSize, false);
                format = 1;
                picture = StudySession.pack(monochrome);
                if (picture.length > budget) {
                    format = 4;
                    picture = deflate(StudyPages.binaryGray(monochrome));
                }
            }
            if (picture.length > budget) {
                format = 2;
                picture = StudyPages.compactThought(entry.summary, entry.items, entry.title, entry.fontSize, false);
            }
        }
        if (budget < 0 || picture.length > budget) { retry(); return; }
        byte[] data = new byte[header + entry.text.length + picture.length];
        data[0] = entry.rows;
        int rowStepCode = enhanced || entry.title == null ? 0 : StudyPages.checklistRowStep(entry.fontSize) - 20;
        data[1] = (byte) (format | rowStepCode << 3);
        data[2] = (byte) entry.text.length;
        data[3] = (byte) (entry.text.length >> 8);
        System.arraycopy(entry.alarms, 0, data, 4, entry.alarms.length);
        System.arraycopy(entry.text, 0, data, header, entry.text.length);
        System.arraycopy(picture, 0, data, header + entry.text.length, picture.length);

        int chunk = host.studyMtu() - 9;
        if (chunk <= 0) { retry(); return; }
        for (int offset = 0; offset < data.length; offset += chunk) {
            int count = Math.min(chunk, data.length - offset);
            byte[] frame = Arrays.copyOf(PassportProtocol.frame('k', id), count + 6);
            frame[3] = (byte) index;
            frame[4] = (byte) offset;
            frame[5] = (byte) (offset >> 8);
            System.arraycopy(data, offset, frame, 6, count);
            host.sendStudy(frame);
        }
        host.sendStudy(new byte[] {'l', (byte) id, (byte) (id >> 8), (byte) index,
                (byte) data.length, (byte) (data.length >> 8)});
        deadline();
    }

    private void deadline() {
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, 15000);
    }
}
