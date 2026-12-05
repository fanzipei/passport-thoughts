package io.github.passportlink.test;

import java.util.Arrays;
import java.io.ByteArrayOutputStream;
import java.util.Random;

public final class PassportProtocolTest {
    public static void main(String[] args) {
        String address = "02:00:00:12:34:56";
        assert PassportProtocol.tagUri(null).equals("passportlink://connect");
        assert PassportProtocol.parseTagUri(PassportProtocol.NFC_LAUNCH_URI) == null;
        String uri = PassportProtocol.tagUri(address);
        assert uri.equals("passportlink://connect/020000123456");
        assert address.equals(PassportProtocol.parseTagUri(uri));
        assert PassportProtocol.parseTagUri(uri + "?extra=1") == null;
        assert PassportProtocol.parseTagUri("https://connect/98C377F4A63E") == null;
        assert PassportProtocol.parseTagUri("passportlink://connect/not-a-device") == null;
        byte[] query = PassportProtocol.frame('V', 0xabcd);
        assert Arrays.equals(query, new byte[] {'V', (byte) 0xcd, (byte) 0xab});
        assert PassportProtocol.requestId(query) == 0xabcd;
        assert "Wi-Fi · 192.168.1.42".equals(PassportProtocol.networkStatus(
            new byte[] {'w', 1, 0, 2, 0, (byte) 192, (byte) 168, 1, 42}));
        assert PassportProtocol.networkStatus(new byte[] {'w', 1, 0}) == null;
        Random random = new Random(12);
        for (int size : new int[] {0, 1, 127, 128, 129, 6264, 8816}) {
            byte[] bitmap = new byte[size];
            random.nextBytes(bitmap);
            assert Arrays.equals(bitmap, unpack(StudySession.pack(bitmap)));
            Arrays.fill(bitmap, (byte) 0xff);
            assert Arrays.equals(bitmap, unpack(StudySession.pack(bitmap)));
        }
        System.out.println("NFC URI and device-status protocol: PASS");
    }

    private static byte[] unpack(byte[] packed) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < packed.length;) {
            int control = packed[i++] & 255;
            if (control >= 128) {
                int value = packed[i++] & 255;
                for (int count = 0; count < control - 128 + 3; count++) out.write(value);
            } else {
                out.write(packed, i, control + 1);
                i += control + 1;
            }
        }
        return out.toByteArray();
    }
}
