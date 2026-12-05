package io.github.passportlink.test;

import java.io.ByteArrayOutputStream;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.TreeMap;
import java.util.regex.Pattern;

final class ThoughtAudio {
    private static final int MAX_FRAMES = 7500;
    static final int MAX_BYTES = 240_000;
    private static final Pattern AUDIO_MARKER = Pattern.compile(
            "[<\\[(【]\\s*(?:sil|silence|no[ _-]+speech|blank[ _-]+audio|noise|music|inaudible|"
            + "静音|无语音|噪音|噪声|杂音|音乐|背景音|听不清)\\s*[>\\])】]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FILLER = Pattern.compile(
            "(?:[嗯呃唔啊哦呣欸诶]+|哈{2,}|um+|uh+|erm+|hmm+|ah+|eh+|oh+)",
            Pattern.CASE_INSENSITIVE);
    private final ByteArrayOutputStream ordered = new ByteArrayOutputStream();
    private final TreeMap<Integer, byte[]> pending = new TreeMap<>();
    final int id;
    private int next, total = -1, size;

    ThoughtAudio(int id) { this.id = id; }

    boolean accept(int sequence, byte[] frame) {
        int length = frame.length - 5;
        if (sequence < 0 || sequence >= MAX_FRAMES || length < 1 || length > 128 || (total >= 0 && sequence >= total)) return false;
        if (sequence < next || pending.containsKey(sequence)) return true;
        if (size + length > MAX_BYTES) return false;
        size += length;
        pending.put(sequence, Arrays.copyOfRange(frame, 5, frame.length));
        for (byte[] chunk; (chunk = pending.remove(next)) != null; next++)
            ordered.write(chunk, 0, chunk.length);
        return true;
    }

    boolean end(int frames) {
        if (frames > MAX_FRAMES || frames < next || (total >= 0 && frames != total) ||
                (!pending.isEmpty() && pending.lastKey() >= frames)) return false;
        total = frames;
        return true;
    }

    int missing() { return !pending.isEmpty() || total > next ? next : -1; }
    boolean complete() { return total >= 0 && total == next; }
    byte[] result() { return ordered.toByteArray(); }

    static int encodeMuLaw(int sample) {
        int sign = sample < 0 ? 0x80 : 0;
        int magnitude = Math.min(32635, Math.abs(sample)) + 132;
        int exponent = 7;
        for (int mask = 0x4000; exponent > 0 && (magnitude & mask) == 0; mask >>= 1) exponent--;
        return ~(sign | (exponent << 4) | ((magnitude >> (exponent + 3)) & 15)) & 255;
    }

    static boolean isSilent(byte[] recording) {
        for (byte sample : recording) {
            // Both signs of zero in the Passport's G.711 mu-law stream.
            if ((sample & 0x7f) != 0x7f) return false;
        }
        return true;
    }

    static boolean hasWords(String transcript) {
        String normalized = Normalizer.normalize(transcript, Normalizer.Form.NFKC);
        String text = AUDIO_MARKER.matcher(normalized).replaceAll(" ");
        for (String token : text.split("[^\\p{L}\\p{M}\\p{N}]+"))
            if (!token.isEmpty() && !FILLER.matcher(token).matches()) return true;
        return false;
    }
}
