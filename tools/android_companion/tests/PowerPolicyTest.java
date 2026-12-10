package io.github.passportlink.test;

public final class PowerPolicyTest {
    public static void main(String[] args) {
        long[] backup = {3000, 6000, 12000, 24000, 48000, 96000, 192000, 300000, 300000};
        for (int i = 0; i < backup.length; i++)
            assert PowerPolicy.backupRetryDelay(i) == backup[i] : "backup retry " + i;
        long[] reconnect = {3500, 7000, 14000, 28000, 56000, 60000, 60000};
        for (int i = 0; i < reconnect.length; i++)
            assert PowerPolicy.reconnectDelay(i) == reconnect[i] : "reconnect " + i;
        assert PowerPolicy.lowLatencyScan(0);
        assert PowerPolicy.lowLatencyScan(1);
        assert !PowerPolicy.lowLatencyScan(2);
        assert !PowerPolicy.lowLatencyScan(20);
        System.out.println("Power policy: bounded exponential backoff and scan modes PASS");
    }
}
