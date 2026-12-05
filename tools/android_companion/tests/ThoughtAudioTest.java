package io.github.passportlink.test;

import java.util.Arrays;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class ThoughtAudioTest {
    private static byte[] frame(int value) { return new byte[] {'A', 0, 0, 0, 0, (byte)value}; }

    public static void main(String[] args) {
        ThoughtAudio audio = new ThoughtAudio(1);
        assert audio.accept(0, frame(11));
        assert audio.accept(2, frame(13));
        assert audio.missing() == 1;
        assert audio.end(4) && !audio.complete();
        assert audio.accept(2, frame(13));
        assert audio.accept(1, frame(12));
        assert audio.missing() == 3 && !audio.complete();
        assert audio.accept(3, frame(14)) && audio.complete();
        assert Arrays.equals(audio.result(), new byte[] {11, 12, 13, 14});
        assert !audio.end(3) && !audio.accept(4, frame(15));
        ThoughtAudio early = new ThoughtAudio(2);
        assert early.end(1) && early.missing() == 0;
        assert early.accept(0, frame(30)) && early.complete();
        assert ThoughtInbox.token(new byte[] {'S', 0, 0}) == null;
        assert ThoughtInbox.token(new byte[] {'S', 1, 2, 0, 15, 16, 32, 64, (byte)128, (byte)255, 3})
                .equals("000f10204080ff03");
        ByteBuffer wav = ByteBuffer.wrap(MyLlmModel.wav(new byte[] {(byte) 255, 0})).order(ByteOrder.LITTLE_ENDIAN);
        assert wav.capacity() == 48 && wav.getInt(4) == 40;
        assert wav.getShort(22) == 1 && wav.getInt(24) == 8000 && wav.getShort(34) == 16;
        assert wav.getInt(40) == 4 && wav.getShort(44) == 0 && wav.getShort(46) == -32124;
        assert ThoughtAudio.encodeMuLaw(0) == 255 && ThoughtAudio.encodeMuLaw(-1) == 127;
        assert ThoughtAudio.encodeMuLaw(32767) == 128 && ThoughtAudio.encodeMuLaw(-32768) == 0;
        assert ThoughtAudio.isSilent(new byte[0]);
        assert ThoughtAudio.isSilent(new byte[] {(byte) 255, 127});
        assert !ThoughtAudio.isSilent(new byte[] {(byte) 255, (byte) 254});
        for (String empty : new String[] {"", "……。", "<sil>", "[背景音] 嗯、啊", "[noise] Um, uh!", "【噪声】 [音乐]"})
            assert !ThoughtAudio.hasWords(empty) : empty;
        for (String note : new String[] {"好", "买米", "2 点", "嗯，明天开会", "嗯明天", "[noise] GitHub Actions", "噪音"})
            assert ThoughtAudio.hasWords(note) : note;
        System.out.println("Audio replay, size limits, silence, noise markers, and short notes: PASS");
    }
}
