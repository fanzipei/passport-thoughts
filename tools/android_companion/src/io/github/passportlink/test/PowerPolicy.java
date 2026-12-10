package io.github.passportlink.test;

/** Pure timing policy shared by background backup and reconnect scheduling. */
final class PowerPolicy {
    private PowerPolicy() {}

    static long backupRetryDelay(int failures) {
        if (failures < 0) throw new IllegalArgumentException("failures");
        int shift = Math.min(failures, 7);
        return Math.min(300000L, 3000L << shift);
    }

    static long reconnectDelay(int failures) {
        if (failures < 0) throw new IllegalArgumentException("failures");
        int shift = Math.min(failures, 5);
        return Math.min(60000L, 3500L << shift);
    }

    static boolean lowLatencyScan(int failures) {
        if (failures < 0) throw new IllegalArgumentException("failures");
        return failures < 2;
    }
}
