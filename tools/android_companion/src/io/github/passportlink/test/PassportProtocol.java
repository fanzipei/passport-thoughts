package io.github.passportlink.test;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

final class PassportProtocol {
    static final UUID SERVICE = UUID.fromString("aa820001-95fe-41db-a8f3-2e96797cf539");
    static final UUID WRITE = UUID.fromString("aa820002-95fe-41db-a8f3-2e96797cf539");
    static final UUID NOTIFY = UUID.fromString("aa820003-95fe-41db-a8f3-2e96797cf539");
    static final UUID CCC = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final Pattern ADDRESS = Pattern.compile("[0-9A-Fa-f]{12}");
    static final String NFC_LAUNCH_URI = "passportlink://connect";
    private static final String NFC_PREFIX = NFC_LAUNCH_URI + "/";

    private PassportProtocol() {}

    static String tagUri(String address) {
        if (address == null) return NFC_LAUNCH_URI;
        String compact = address.replace(":", "");
        if (!ADDRESS.matcher(compact).matches()) throw new IllegalArgumentException("Invalid BLE address");
        return NFC_PREFIX + compact.toUpperCase(Locale.ROOT);
    }

    static String parseTagUri(String uri) {
        if (uri == null || !uri.startsWith(NFC_PREFIX)) return null;
        String compact = uri.substring(NFC_PREFIX.length());
        if (!ADDRESS.matcher(compact).matches()) return null;
        StringBuilder address = new StringBuilder();
        for (int i = 0; i < compact.length(); i += 2) {
            if (i != 0) address.append(':');
            address.append(compact, i, i + 2);
        }
        return address.toString().toUpperCase(Locale.ROOT);
    }

    static byte[] frame(char op, int id) {
        return new byte[] {(byte) op, (byte) id, (byte) (id >> 8)};
    }

    static int requestId(byte[] frame) {
        return (frame[1] & 255) | ((frame[2] & 255) << 8);
    }

    static String networkStatus(byte[] frame) {
        if (frame.length != 9 || frame[0] != 'w') return null;
        String ip = String.format(Locale.ROOT, "%d.%d.%d.%d",
                frame[5] & 255, frame[6] & 255, frame[7] & 255, frame[8] & 255);
        switch (frame[3] & 255) {
            case 0: return "Wi-Fi 未配置";
            case 1: return "正在加入 Wi-Fi";
            case 2: return "Wi-Fi · " + ip;
            case 3: return "问答网关在线 · " + ip;
            case 4: return "Wi-Fi 连接失败 · " + (frame[4] & 255);
            default: return "设备返回未知 Wi-Fi 状态";
        }
    }
}
