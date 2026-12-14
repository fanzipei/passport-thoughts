package io.github.passportlink.test;
import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One main-thread GATT connection shared by the device screen and foreground service. */
final class PassportLink {
    private static PassportLink instance;
    private final Context context;
    private final android.content.SharedPreferences preferences;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, BluetoothDevice> found = new LinkedHashMap<>();
    private final ArrayDeque<byte[]> outbox = new ArrayDeque<>();
    private static final long SCAN_MS = 9000;
    private MainActivity ui;
    private boolean visible, background;
    private String currentAddress, title, explanation;

    static PassportLink get(Context context) {
        if (instance == null) instance = new PassportLink(context.getApplicationContext());
        return instance;
    }

    private PassportLink(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE);
        remembered = preferences.getString("passport", null);
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        bluetooth = manager == null ? null : manager.getAdapter();
        thoughtSession = new ThoughtSession(this);
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(bondReceiver, filter, Context.RECEIVER_EXPORTED);
        else context.registerReceiver(bondReceiver, filter);
    }

    Context getApplicationContext() { return context; }
    String remembered() { return remembered; }
    boolean verified() { return verified; }
    String tagAddress() { return verified ? currentAddress : remembered; }

    void attach(MainActivity activity) { ui = activity; }

    boolean backgroundEnabled() { return preferences.getBoolean("background_receive", true); }

    void setBackgroundEnabled(boolean enabled) {
        preferences.edit().putBoolean("background_receive", enabled).apply();
        if (enabled) ensureBackground();
        else {
            background = false;
            context.stopService(new Intent(context, PassportService.class));
        }
    }

    void resume(MainActivity activity) {
        ui = activity;
        if (!visible && background && scanning != null) stopScan();
        visible = true;
        if (title != null) ui.show(title, explanation);
        ui.setDeviceButtons(verified, remembered != null);
        ui.thoughtChanged();
        ensureBackground();
        reconnectFailures = 0;
        main.removeCallbacks(reconnect);
        reconnectRemembered();
        thoughtSession.resumeInbox();
    }

    void pause(MainActivity activity) {
        if (ui != activity) return;
        visible = false;
        if (!background || remembered == null) {
            main.removeCallbacks(reconnect);
            stopScan();
            if (!backgroundEnabled() && remembered != null) closeLink();
        } else if (scanning != null) {
            stopScan();
            retryRemembered();
        }
    }

    void detach(MainActivity activity) {
        if (ui != activity) return;
        ui = null;
        if (!background) closeLink();
    }

    void ensureBackground() {
        if (visible && backgroundEnabled() && remembered != null && permitted() && !background) {
            background = PassportService.begin(context);
            if (background && ui != null) ui.allowProcessingNotifications();
        }
    }

    void serviceState(boolean running) {
        background = running;
        if (running) {
            reconnectRemembered();
            thoughtSession.resumeInbox();
        } else if (!visible) {
            main.removeCallbacks(reconnect);
            stopScan();
            closeLink();
        }
    }

    void openTag(String address) {
        if (address.equals(currentAddress) && link != null) {
            if (subscribed) query();
        } else scan(address);
    }

    void scan(String target) {
        reconnectFailures = 0;
        startScan(target);
    }

    private void show(String title, String explanation) {
        this.title = title;
        this.explanation = explanation;
        if (ui != null) ui.show(title, explanation);
    }

    void thoughtChanged() { if (ui != null && visible) ui.thoughtChanged(); }
    void thoughtStatus(String value) { if (ui != null) ui.thoughtStatus(value); }
    void allowProcessingNotifications() { if (ui != null) ui.allowProcessingNotifications(); }

    private String remembered;
    private int reconnectFailures;
    private int forgetRequest = -1;
    private final Runnable reconnect = this::reconnectRemembered;

    private void reconnectRemembered() {
        if ((!visible && (!background || remembered == null)) || link != null || scanning != null || !permitted() || bluetooth == null) return;
        if (remembered != null) { startScan(remembered); return; }
        if (!bluetooth.isEnabled() || preferences.getBoolean("forget_bond_migration", false)) return;
        String previous = null;
        try {
            for (BluetoothDevice device : bluetooth.getBondedDevices()) {
                if (!"Passport Voice".equals(device.getName())) continue;
                if (previous != null) return;
                previous = device.getAddress();
            }
        } catch (SecurityException ignored) { return; }
        if (previous != null) startScan(previous);
    }
    private BluetoothAdapter bluetooth;
    private BluetoothLeScanner scanner;
    private ScanCallback scanning;
    private BluetoothGatt link;
    private BluetoothGattCharacteristic tx;
    private byte[] inFlight;
    private int nextId, expectedStatus = -1;
    private boolean subscribed, verified, bondRetry;
    private boolean thoughtMode, discovering;
    private int negotiatedMtu = 23;
    final ThoughtSession thoughtSession;
    private final BroadcastReceiver bondReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) {
                if (!permitted() || bluetooth == null) return;
                if (bluetooth.isEnabled()) reconnectRemembered();
                else {
                    stopScan();
                    closeLink();
                    main.removeCallbacks(reconnect);
                }
                return;
            }
            BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (device == null || link == null || !device.equals(link.getDevice())) return;
            int state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE);
            if (state == BluetoothDevice.BOND_BONDING) {
                show("等待蓝牙配对", "如果手机要求 PIN，输入 Passport 屏幕上的六位数字。");
            } else if (state == BluetoothDevice.BOND_BONDED && subscribed && !verified) {
                main.postDelayed(() -> { if (subscribed) { announceThought(); if (!verified) query(); } }, 250);
            }
        }
    };

    boolean permitted() {
        if (Build.VERSION.SDK_INT >= 31)
            return context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void retryRemembered() {
        main.removeCallbacks(reconnect);
        if ((visible || background) && remembered != null)
            main.postDelayed(reconnect, PowerPolicy.reconnectDelay(reconnectFailures++));
    }

    private void startScan(String target) {
        if (remembered != null && target != null && !remembered.equals(target)) {
            show("已记住另一台 Passport", "请先在 App 中移除已记住的设备。");
            return;
        }
        if (!permitted()) {
            if (ui != null) ui.requestBluetooth(target);
            return;
        }
        if (bluetooth == null || !bluetooth.isEnabled()) {
            show("蓝牙未开启", "请打开手机蓝牙，然后重试。");
            if (bluetooth != null && visible) retryRemembered();
            return;
        }
        stopScan();
        closeLink();
        found.clear();
        if (ui != null) ui.clearDevices();
        scanner = bluetooth.getBluetoothLeScanner();
        if (scanner == null) { show("无法扫描", "请在系统设置中重新开启蓝牙。"); retryRemembered(); return; }
        ScanFilter.Builder filter = new ScanFilter.Builder().setServiceUuid(new ParcelUuid(PassportProtocol.SERVICE));
        if (target != null) filter.setDeviceAddress(target);
        ScanCallback callback = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult result) {
                main.post(() -> {
                    if (scanning != this) return;
                    BluetoothDevice device = result.getDevice();
                    if (target != null) {
                        if (target.equals(device.getAddress())) connect(device);
                    } else if (!found.containsKey(device.getAddress())) {
                        found.put(device.getAddress(), device);
                        if (ui != null && visible) ui.deviceFound(device.getAddress(), () -> connect(device));
                        show("找到 " + found.size() + " 台设备", "选择你要连接的 Passport。");
                    }
                });
            }
            @Override public void onScanFailed(int error) {
                main.post(() -> {
                    if (scanning != this) return;
                    stopScan();
                    show("扫描失败", "系统蓝牙扫描错误 " + error + "。请重新开启蓝牙后再试。");
                    retryRemembered();
                });
            }
        };
        scanning = callback;
        int scanMode = !visible ? ScanSettings.SCAN_MODE_LOW_POWER : PowerPolicy.lowLatencyScan(reconnectFailures) ?
                ScanSettings.SCAN_MODE_LOW_LATENCY : ScanSettings.SCAN_MODE_BALANCED;
        try {
            scanner.startScan(Arrays.asList(filter.build()),
                    new ScanSettings.Builder().setScanMode(scanMode).build(), callback);
        } catch (SecurityException e) {
            stopScan();
            show("无法扫描", "请检查蓝牙权限。");
            return;
        }
        show(target == null ? "正在扫描附近设备" : "正在寻找标签对应设备",
                "请保持 Passport 开机。如果电脑已连接它，先断开电脑端。");
        // A filtered low-power scan stays registered while the device sleeps.
        // Repeated short scans can miss the entire wake/recording window.
        if (!visible && background && target != null) return;
        main.postDelayed(() -> {
            if (scanning != callback) return;
            stopScan();
            if (found.isEmpty()) show("未找到 Passport",
                    "确认设备在附近，且未连接电脑。Android 11 及以下请打开系统定位。");
            retryRemembered();
        }, SCAN_MS);
    }

    private void stopScan() {
        if (scanning != null && scanner != null) {
            try { scanner.stopScan(scanning); } catch (SecurityException ignored) {}
        }
        scanning = null;
        scanner = null;
    }

    private void connect(BluetoothDevice device) {
        if (remembered != null && !remembered.equals(device.getAddress())) {
            show("已记住另一台 Passport", "请先在 App 中移除已记住的设备。");
            return;
        }
        stopScan();
        closeLink();
        if (ui != null) ui.clearDevices();
        currentAddress = device.getAddress();
        show("正在连接 Passport", currentAddress);
        try {
            link = device.connectGatt(context, false, callbacks, BluetoothDevice.TRANSPORT_LE);
        } catch (SecurityException e) {
            fail("请检查附近设备权限。");
            return;
        }
        BluetoothGatt attempt = link;
        main.postDelayed(() -> {
            if (attempt != null && link == attempt && !verified) fail("连接超时。确认 Passport 未被电脑占用，并完成手机上的配对。");
        }, 45000);
        if (attempt == null) fail("系统无法建立蓝牙连接。");
    }

    private final BluetoothGattCallback callbacks = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt gatt, int code, int state) {
            main.post(() -> {
                if (gatt != link) return;
                if (code != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
                    fail("蓝牙已断开（" + code + "）。可重新扫描或碰一下标签。");
                } else if (state == BluetoothProfile.STATE_CONNECTED) {
                    reconnectFailures = 0;
                    show("蓝牙已连接，正在验证", "首次连接可能出现 PIN 配对窗口。");
                    if (!gatt.requestMtu(247)) discoverServices(gatt);
                    else main.postDelayed(() -> { if (gatt == link) discoverServices(gatt); }, 2200);
                }
            });
        }

        @Override public void onMtuChanged(BluetoothGatt gatt, int mtu, int code) {
            main.post(() -> {
                if (gatt != link) return;
                if (code == BluetoothGatt.GATT_SUCCESS) negotiatedMtu = Math.max(23, Math.min(247, mtu));
                discoverServices(gatt);
            });
        }

        @Override public void onServicesDiscovered(BluetoothGatt gatt, int code) {
            main.post(() -> {
                if (gatt != link) return;
                BluetoothGattService service = gatt.getService(PassportProtocol.SERVICE);
                if (code != BluetoothGatt.GATT_SUCCESS || service == null) {
                    fail("没读到问答固件的蓝牙服务。");
                    return;
                }
                tx = service.getCharacteristic(PassportProtocol.WRITE);
                BluetoothGattCharacteristic notify = service.getCharacteristic(PassportProtocol.NOTIFY);
                BluetoothGattDescriptor ccc = notify == null ? null : notify.getDescriptor(PassportProtocol.CCC);
                if (tx == null || ccc == null || !gatt.setCharacteristicNotification(notify, true)
                        || !enableNotifications(gatt, ccc)) fail("订阅设备状态失败。");
            });
        }

        @Override public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor d, int code) {
            main.post(() -> {
                if (gatt != link || !PassportProtocol.CCC.equals(d.getUuid())) return;
                if (code != BluetoothGatt.GATT_SUCCESS) { fail("设备拒绝订阅状态（" + code + "）。"); return; }
                subscribed = true;
                sendNext();
                main.postDelayed(() -> { if (gatt == link) { announceThought(); if (expectedStatus == -1) query(); } }, 300);
            });
        }

        @Override public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic ch, byte[] data) {
            if (PassportProtocol.NOTIFY.equals(ch.getUuid())) {
                byte[] copy = data.clone();
                main.post(() -> { if (gatt == link) receive(copy); });
            }
        }

        @Override public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic ch) {
            if (Build.VERSION.SDK_INT < 33 && ch.getValue() != null)
                onCharacteristicChanged(gatt, ch, ch.getValue());
        }

        @Override public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic ch, int code) {
            main.post(() -> {
                if (gatt != link || inFlight == null || !PassportProtocol.WRITE.equals(ch.getUuid())) return;
                inFlight = null;
                if (code == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION
                        || code == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION) {
                    show("等待配对验证", "按安卓系统提示输入 Passport 屏幕上的 PIN。");
                    if (!bondRetry) {
                        bondRetry = true;
                        if (gatt.getDevice().getBondState() == BluetoothDevice.BOND_NONE)
                            gatt.getDevice().createBond();
                        else if (gatt.getDevice().getBondState() == BluetoothDevice.BOND_BONDED)
                            main.postDelayed(() -> { if (gatt == link) { announceThought(); if (!verified) query(); } }, 500);
                    }
                } else if (code != BluetoothGatt.GATT_SUCCESS) {
                    show("暂未读到设备状态", "蓝牙写入错误 " + code + "。可以刷新状态重试。");
                    if (ui != null) ui.setDeviceButtons(true, remembered != null);
                }
                sendNext();
            });
        }
    };

    private void discoverServices(BluetoothGatt gatt) {
        if (discovering) return;
        discovering = true;
        if (!gatt.discoverServices()) fail("无法发现 Passport 的蓝牙服务。");
    }

    private void announceThought() {
        if (subscribed && !thoughtMode) queue(new byte[] {'M', 0, 0, 1});
    }

    @SuppressWarnings("deprecation")
    private boolean enableNotifications(BluetoothGatt gatt, BluetoothGattDescriptor descriptor) {
        byte[] value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
        if (Build.VERSION.SDK_INT >= 33) return gatt.writeDescriptor(descriptor, value) == 0;
        descriptor.setValue(value);
        return gatt.writeDescriptor(descriptor);
    }

    private void receive(byte[] packet) {
        if (packet.length < 3) return;
        int id = PassportProtocol.requestId(packet);
        if (packet[0] == 'v' && packet.length == 4) { thoughtSession.receive(packet); return; }
        if (packet[0] == 'b' && packet.length == 4) {
            if (id == forgetRequest) {
                forgetRequest = -1;
                if (packet[3] == 1) forgetLocally();
                else show("未能移除", "请在 Passport 连接时重新尝试。");
            } else if (!thoughtMode && id == 0 && packet[3] == 0) {
                closeLink();
                show("这台 Passport 已绑定", "请先在原手机的 App 中移除这台 Passport。");
            }
            return;
        }
        if (packet[0] == 'H' && packet.length == 4) {
            if ((packet[3] & 4) != 0) {
                thoughtMode = true;
                if ((packet[3] & 16) != 0 && !preferences.getBoolean("hardware_binding", false))
                    preferences.edit().putBoolean("hardware_binding", true).apply();
                if (remembered == null && currentAddress != null) {
                    remembered = currentAddress;
                    preferences.edit().putString("passport", remembered).apply();
                    ensureBackground();
                    if (ui != null) ui.setDeviceButtons(verified, true);
                }
                thoughtSession.receive(packet);
            } else queue(PassportProtocol.frame('I', id));
            if (expectedStatus == -1 || !verified) query();
            return;
        }
        String network = PassportProtocol.networkStatus(packet);
        if (network != null && id == expectedStatus) {
            verified = true;
            show("互联成功", network + "\n" + currentAddress);
            if (ui != null) ui.setDeviceButtons(true, true);
            return;
        }
        if (thoughtMode) thoughtSession.receive(packet);
    }

    void query() {
        if (!subscribed || link == null) return;
        expectedStatus = nextId = (nextId + 1) & 0xffff;
        queue(PassportProtocol.frame('V', expectedStatus));
    }

    private void queue(byte[] packet) {
        if (outbox.size() >= 900) return;
        outbox.add(packet);
        sendNext();
    }

    boolean supportsThought() { return thoughtMode && subscribed && link != null; }
    int thoughtMtu() { return negotiatedMtu; }
    void sendThought(byte[] packet) { if (supportsThought()) queue(packet); }
    void clearBackupFrames() {
        outbox.removeIf(packet -> packet[0] == 'j' || packet[0] == 'k' || packet[0] == 'l');
    }
    void prioritizeAudio() {
        outbox.removeIf(packet -> packet[0] == 'N' || packet[0] == 'B' || packet[0] == 'C'
                || packet[0] == 'R' || packet[0] == 'Z' || packet[0] == 'r');
    }
    void requestAudioFrame(int request, int sequence) {
        if (!supportsThought()) return;
        outbox.removeIf(packet -> packet[0] == 'r');
        outbox.addFirst(new byte[] {'r', (byte)request, (byte)(request >> 8), (byte)sequence, (byte)(sequence >> 8)});
        sendNext();
    }
    void sendThoughtPage(List<byte[]> packets, int id) {
        if (!supportsThought()) return;
        outbox.removeIf(packet -> (packet[0] == 'N' || packet[0] == 'B' || packet[0] == 'C'
                         || packet[0] == 'R' || packet[0] == 'Z') && PassportProtocol.requestId(packet) != id);
        if (outbox.size() + packets.size() > 900) {
            thoughtStatus("传输队列已满，请稍后重试。");
            return;
        }
        outbox.addAll(packets);
        sendNext();
    }

    @SuppressWarnings("deprecation")
    private void sendNext() {
        if (!subscribed || link == null || tx == null || inFlight != null || outbox.isEmpty()) return;
        inFlight = outbox.remove();
        boolean done;
        if (Build.VERSION.SDK_INT >= 33)
            done = link.writeCharacteristic(tx, inFlight, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == 0;
        else {
            tx.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            tx.setValue(inFlight);
            done = link.writeCharacteristic(tx);
        }
        if (!done) {
            inFlight = null;
            show("蓝牙正忙", "点击刷新状态重试。");
            if (ui != null) ui.setDeviceButtons(true, remembered != null);
        }
    }

    private void closeLink() {
        forgetRequest = -1;
        BluetoothGatt old = link;
        link = null;
        if (old != null) {
            try { old.disconnect(); old.close(); } catch (SecurityException ignored) {}
        }
        tx = null;
        inFlight = null;
        outbox.clear();
        subscribed = verified = bondRetry = false;
        thoughtMode = discovering = false;
        negotiatedMtu = 23;
        thoughtSession.lostLink();
        expectedStatus = -1;
        currentAddress = null;
        if (ui != null) ui.setDeviceButtons(false, remembered != null);
    }

    private void fail(String message) {
        closeLink();
        show("互联未完成", message);
        retryRemembered();
    }

    private void forgetLocally() {
        remembered = null;
        background = false;
        context.stopService(new Intent(context, PassportService.class));
        preferences.edit().remove("passport").remove("hardware_binding")
                .putBoolean("forget_bond_migration", true).apply();
        main.removeCallbacks(reconnect);
        stopScan();
        closeLink();
        show("已移除", "可以重新扫描或碰 NFC 连接。");
    }

    void forgetPassport() {
        if (!preferences.getBoolean("hardware_binding", false)) { forgetLocally(); return; }
        if (!supportsThought()) {
            show("请先连回 Passport", "连接后才能在手机和 Passport 上一起移除绑定。");
            return;
        }
        if (forgetRequest >= 0) return;
        final int request = nextId = (nextId + 1) & 0xffff;
        forgetRequest = request;
        outbox.addFirst(PassportProtocol.frame('f', request));
        sendNext();
        main.postDelayed(() -> {
            if (forgetRequest != request) return;
            forgetRequest = -1;
            show("未收到移除确认", "请重试。");
        }, 6000);
    }

}
