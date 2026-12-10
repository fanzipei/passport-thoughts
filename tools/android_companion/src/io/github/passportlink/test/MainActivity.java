package io.github.passportlink.test;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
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
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.Ndef;
import android.nfc.tech.NdefFormatable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int PERMISSIONS = 30;
    private static final int MIC_PERMISSION = 31;
    private static final long SCAN_MS = 9000;
    private static final int BG = 0xfffafafb;
    private static final int INK = 0xff191a23;
    private static final int MUTED = 0xff636577;
    private static final int ACCENT = 0xff4e46a3;
    private static final int RULE = 0xffe9e9f0;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicInteger writingTag = new AtomicInteger();
    private int tagWriteId;
    private final Map<String, BluetoothDevice> found = new LinkedHashMap<>();
    private final ArrayDeque<byte[]> outbox = new ArrayDeque<>();
    private TextView status, detail, nfcStatus;
    private LinearLayout deviceList;
    private Button scanButton, refreshButton, disconnectButton;
    private boolean visible;
    private String remembered;
    private int reconnectFailures;
    private int forgetRequest = -1;
    private final Runnable reconnect = this::reconnectRemembered;

    private void reconnectRemembered() {
        if (!visible || link != null || scanning != null || !permitted() || bluetooth == null) return;
        if (remembered != null) { startScan(remembered); return; }
        if (!bluetooth.isEnabled() || getPreferences(MODE_PRIVATE).getBoolean("forget_bond_migration", false)) return;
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
    private boolean studyMode, discovering;
    private int negotiatedMtu = 23;
    private StudySession study;
    private LinearLayout studyHistory;
    private final Set<String> expandedThoughts = new HashSet<>();
    private ThoughtSwipeRow openSwipeRow;
    private TextView studyProgress;
    private TextView deviceShortcut;
    private EditText studyInput;
    private ImageButton voiceButton;
    private PhoneThoughtRecorder phoneRecorder;
    private boolean discardPhoneRecording;
    private String pendingPermissionTarget, currentAddress;

    private final BroadcastReceiver bondReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (device == null || link == null || !device.equals(link.getDevice())) return;
            int state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE);
            if (state == BluetoothDevice.BOND_BONDING) {
                show("等待蓝牙配对", "如果手机要求 PIN，输入 Passport 屏幕上的六位数字。");
            } else if (state == BluetoothDevice.BOND_BONDED && subscribed && !verified) {
                main.postDelayed(() -> { if (subscribed) { announceStudy(); if (!verified) query(); } }, 250);
            }
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        bluetooth = manager == null ? null : manager.getAdapter();
        remembered = getPreferences(MODE_PRIVATE).getString("passport", null);
        study = StudySession.attach(this);
        makeScreen();
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(bondReceiver, filter, RECEIVER_EXPORTED);
        else registerReceiver(bondReceiver, filter);
        acceptTag(getIntent());
    }

    @Override public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        acceptTag(intent);
    }

    @Override public void onPause() {
        super.onPause();
        visible = false;
        if (phoneRecorder != null && !phoneRecorder.isStopping()) {
            discardPhoneRecording = true;
            phoneRecorder.stop();
            studyStatus("离开录音页面，已取消本次录音。");
        }
        main.removeCallbacks(reconnect);
        stopScan();
        cancelTagWriter();
    }

    @Override public void onResume() {
        super.onResume();
        visible = true;
        reconnectFailures = 0;
        reconnect.run();
        study.resumeInbox();
    }

    private void retryRemembered() {
        main.removeCallbacks(reconnect);
        if (visible && remembered != null)
            main.postDelayed(reconnect, PowerPolicy.reconnectDelay(reconnectFailures++));
    }

    @Override public void onDestroy() {
        stopScan();
        closeLink();
        study.detach(this);
        main.removeCallbacksAndMessages(null);
        unregisterReceiver(bondReceiver);
        super.onDestroy();
    }

    private void acceptTag(Intent intent) {
        if (!NfcAdapter.ACTION_NDEF_DISCOVERED.equals(intent.getAction())) return;
        String uri = intent.getDataString();
        boolean launchOnly = PassportProtocol.NFC_LAUNCH_URI.equals(uri);
        String target = launchOnly ? remembered : PassportProtocol.parseTagUri(uri);
        if ((!launchOnly && target == null) || intent.getParcelableExtra(NfcAdapter.EXTRA_TAG) == null) {
            show("标签无法识别", "请用本 App 写入一张 Passport 配对标签。");
            return;
        }
        nfcStatus.setText("已通过 NFC 打开闪念。");
        if (target == null) return;
        if (target.equals(currentAddress) && link != null) {
            if (subscribed) query();
        }
        else { reconnectFailures = 0; startScan(target); }
    }

    private boolean permitted() {
        if (Build.VERSION.SDK_INT >= 31)
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == MIC_PERMISSION) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                startPhoneRecording();
            else studyStatus("请允许麦克风权限后再录音。");
            return;
        }
        if (code != PERMISSIONS) return;
        String target = pendingPermissionTarget;
        pendingPermissionTarget = null;
        if (permitted()) { reconnectFailures = 0; startScan(target); }
        else show("缺少蓝牙权限", "请允许附近设备权限，再扫描或重新碰一下标签。");
    }

    private void startScan(String target) {
        if (remembered != null && target != null && !remembered.equals(target)) {
            show("已记住另一台 Passport", "请先在 App 中移除已记住的设备。");
            return;
        }
        if (!permitted()) {
            pendingPermissionTarget = target;
            requestPermissions(Build.VERSION.SDK_INT >= 31
                    ? new String[] {Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                    : new String[] {Manifest.permission.ACCESS_FINE_LOCATION}, PERMISSIONS);
            return;
        }
        if (bluetooth == null || !bluetooth.isEnabled()) {
            show("蓝牙未开启", "请打开手机蓝牙，然后重试。");
            if (bluetooth != null) retryRemembered();
            return;
        }
        stopScan();
        closeLink();
        found.clear();
        deviceList.removeAllViews();
        scanner = bluetooth.getBluetoothLeScanner();
        if (scanner == null) { show("无法扫描", "请在系统设置中重新开启蓝牙。"); return; }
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
                        Button row = button("Passport Voice  ·  " + device.getAddress(), false);
                        row.setOnClickListener(view -> connect(device));
                        deviceList.addView(row);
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
        int scanMode = PowerPolicy.lowLatencyScan(reconnectFailures) ?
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
        deviceList.removeAllViews();
        currentAddress = device.getAddress();
        show("正在连接 Passport", currentAddress);
        try {
            link = device.connectGatt(this, false, callbacks, BluetoothDevice.TRANSPORT_LE);
        } catch (SecurityException e) {
            fail("请检查附近设备权限。");
            return;
        }
        BluetoothGatt attempt = link;
        main.postDelayed(() -> {
            if (link == attempt && !verified) fail("连接超时。确认 Passport 未被电脑占用，并完成手机上的配对。");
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
                main.postDelayed(() -> { if (gatt == link) { announceStudy(); if (expectedStatus == -1) query(); } }, 300);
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
                            main.postDelayed(() -> { if (gatt == link) { announceStudy(); if (!verified) query(); } }, 500);
                    }
                } else if (code != BluetoothGatt.GATT_SUCCESS) {
                    show("暂未读到设备状态", "蓝牙写入错误 " + code + "。可以刷新状态重试。");
                    refreshButton.setEnabled(true);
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

    private void announceStudy() {
        if (subscribed && !studyMode) queue(new byte[] {'M', 0, 0, 1});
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
        if (packet[0] == 'v' && packet.length == 4) { study.receive(packet); return; }
        if (packet[0] == 'b' && packet.length == 4) {
            if (id == forgetRequest) {
                forgetRequest = -1;
                if (packet[3] == 1) forgetLocally();
                else show("未能移除", "请在 Passport 连接时重新尝试。");
            } else if (!studyMode && id == 0 && packet[3] == 0) {
                closeLink();
                show("这台 Passport 已绑定", "请先在原手机的 App 中移除这台 Passport。");
            }
            return;
        }
        if (packet[0] == 'H' && packet.length == 4) {
            if ((packet[3] & 4) != 0) {
                studyMode = true;
                if ((packet[3] & 16) != 0 && !getPreferences(MODE_PRIVATE).getBoolean("hardware_binding", false))
                    getPreferences(MODE_PRIVATE).edit().putBoolean("hardware_binding", true).apply();
                if (remembered == null && currentAddress != null) {
                    remembered = currentAddress;
                    getPreferences(MODE_PRIVATE).edit().putString("passport", remembered).apply();
                    disconnectButton.setEnabled(true);
                }
                study.receive(packet);
            } else queue(PassportProtocol.frame('I', id));
            if (expectedStatus == -1 || !verified) query();
            return;
        }
        String network = PassportProtocol.networkStatus(packet);
        if (network != null && id == expectedStatus) {
            verified = true;
            show("互联成功", network + "\n" + currentAddress);
            refreshButton.setEnabled(true);
            disconnectButton.setEnabled(true);
            return;
        }
        if (studyMode) study.receive(packet);
    }

    private void query() {
        if (!subscribed || link == null) return;
        expectedStatus = nextId = (nextId + 1) & 0xffff;
        queue(PassportProtocol.frame('V', expectedStatus));
    }

    private void queue(byte[] packet) {
        if (outbox.size() >= 900) return;
        outbox.add(packet);
        sendNext();
    }

    boolean supportsStudy() { return studyMode && subscribed && link != null; }
    int studyMtu() { return negotiatedMtu; }
    void sendStudy(byte[] packet) { if (supportsStudy()) queue(packet); }
    void clearBackupFrames() {
        outbox.removeIf(packet -> packet[0] == 'j' || packet[0] == 'k' || packet[0] == 'l');
    }
    void prioritizeAudio() {
        outbox.removeIf(packet -> packet[0] == 'B' || packet[0] == 'C' || packet[0] == 'R' || packet[0] == 'Z' || packet[0] == 'r');
    }
    void requestAudioFrame(int request, int sequence) {
        if (!supportsStudy()) return;
        outbox.removeIf(packet -> packet[0] == 'r');
        outbox.addFirst(new byte[] {'r', (byte)request, (byte)(request >> 8), (byte)sequence, (byte)(sequence >> 8)});
        sendNext();
    }
    void sendStudyPage(List<byte[]> packets, int id) {
        if (!supportsStudy()) return;
        outbox.removeIf(packet -> (packet[0] == 'B' || packet[0] == 'C' || packet[0] == 'R' || packet[0] == 'Z')
                         && PassportProtocol.requestId(packet) != id);
        if (outbox.size() + packets.size() > 900) {
            studyStatus("传输队列已满，请稍后重试。");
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
            refreshButton.setEnabled(true);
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
        studyMode = discovering = false;
        negotiatedMtu = 23;
        study.lostLink();
        expectedStatus = -1;
        currentAddress = null;
        if (refreshButton != null) {
            refreshButton.setEnabled(false);
            disconnectButton.setEnabled(remembered != null);
        }
    }

    private void fail(String message) {
        closeLink();
        show("互联未完成", message);
        retryRemembered();
    }

    private void forgetLocally() {
        remembered = null;
        getPreferences(MODE_PRIVATE).edit().remove("passport").remove("hardware_binding")
                .putBoolean("forget_bond_migration", true).apply();
        main.removeCallbacks(reconnect);
        stopScan();
        closeLink();
        show("已移除", "可以重新扫描或碰 NFC 连接。");
    }

    private void forgetPassport() {
        if (!getPreferences(MODE_PRIVATE).getBoolean("hardware_binding", false)) { forgetLocally(); return; }
        if (!supportsStudy()) {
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

    private void prepareTag() {
        NfcAdapter nfc = NfcAdapter.getDefaultAdapter(this);
        if (nfc == null || !nfc.isEnabled()) {
            nfcStatus.setText("请先打开手机 NFC。");
            return;
        }
        String uri = PassportProtocol.tagUri(verified ? currentAddress : remembered);
        new AlertDialog.Builder(this)
            .setTitle("恢复 NFC 唤起")
            .setMessage("这会替换所触碰标签的现有内容。确认后只需把手机贴到这台 Passport。")
            .setNegativeButton("取消", null)
            .setPositiveButton("开始写入", (dialog, button) -> writeTag(nfc, uri))
            .show();
    }

    private void writeTag(NfcAdapter nfc, String uri) {
        NdefMessage message = new NdefMessage(new NdefRecord[] {
            NdefRecord.createUri(uri), NdefRecord.createApplicationRecord(getPackageName())
        });
        int attempt = ++tagWriteId;
        writingTag.set(attempt);
        nfcStatus.setText("等待触碰 Passport 的 NFC 标签…");
        nfc.enableReaderMode(this, tag -> {
            if (!writingTag.compareAndSet(attempt, 0)) return;
            String result = saveTag(tag, message);
            main.post(() -> {
                if (tagWriteId != attempt || isDestroyed()) return;
                nfc.disableReaderMode(this);
                nfcStatus.setText(result);
            });
        }, NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS, null);
        main.postDelayed(() -> {
            if (writingTag.compareAndSet(attempt, 0)) {
                nfc.disableReaderMode(this);
                nfcStatus.setText("写入等待超时，可以再试。");
            }
        }, 20000);
    }

    private String saveTag(Tag tag, NdefMessage message) {
        try {
            Ndef ndef = Ndef.get(tag);
            if (ndef != null) {
                try (Ndef connected = ndef) {
                    connected.connect();
                    if (!connected.isWritable()) return "这个标签是只读的。";
                    if (message.toByteArray().length > connected.getMaxSize()) return "标签空间不足。";
                    connected.writeNdefMessage(message);
                    NdefMessage read = connected.getNdefMessage();
                    if (read == null || !Arrays.equals(read.toByteArray(), message.toByteArray()))
                        return "写入后没有读到相同内容，请重试。";
                }
                return "已写入并读回。退到桌面，再碰一次标签测试启动。";
            }
            NdefFormatable form = NdefFormatable.get(tag);
            if (form == null) return "此标签不支持写入 NDEF。";
            try (NdefFormatable connected = form) {
                connected.connect();
                connected.format(message);
            }
            return "已初始化并写入。退到桌面，再碰一次标签验证。";
        } catch (Exception e) {
            return "标签写入失败。请让手机贴住标签直至提示完成。";
        }
    }

    private void cancelTagWriter() {
        if (writingTag.getAndSet(0) == 0) return;
        NfcAdapter nfc = NfcAdapter.getDefaultAdapter(this);
        if (nfc != null) nfc.disableReaderMode(this);
        if (nfcStatus != null) nfcStatus.setText("已取消标签写入。");
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable surface(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        view.setLineSpacing(dp(3), 1f);
        return view;
    }

    private ImageButton composerButton(int icon, String description, boolean primary) {
        ImageButton button = new ImageButton(this);
        button.setImageResource(icon);
        button.setImageTintList(ColorStateList.valueOf(primary ? Color.WHITE : ACCENT));
        button.setContentDescription(description);
        button.setTooltipText(description);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x44ffffff : 0x224e46a3),
                surface(primary ? ACCENT : 0xffeeeef6, 14), null));
        return button;
    }

    private void hideComposerKeyboard() {
        getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(studyInput.getWindowToken(), 0);
    }

    private void setVoiceButton(boolean recording) {
        String description = recording ? "停止录音并整理" : "录制闪念";
        voiceButton.setImageResource(recording ? R.drawable.ic_stop_recording : R.drawable.ic_microphone);
        voiceButton.setContentDescription(description);
        voiceButton.setTooltipText(description);
        voiceButton.setEnabled(true);
    }

    private void togglePhoneRecording() {
        if (phoneRecorder != null) {
            study.prepareRecordingProcessing();
            phoneRecorder.stop();
            voiceButton.setEnabled(false);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, MIC_PERMISSION);
            return;
        }
        startPhoneRecording();
    }

    private void startPhoneRecording() {
        if (phoneRecorder != null || isFinishing() || isDestroyed()) return;
        hideComposerKeyboard();
        discardPhoneRecording = false;
        phoneRecorder = new PhoneThoughtRecorder(main, (recorder, audio) -> {
            if (isDestroyed() || phoneRecorder != recorder) return;
            phoneRecorder = null;
            setVoiceButton(false);
            if (discardPhoneRecording) return;
            if (audio == null) studyStatus("无法录音，请检查麦克风权限或稍后重试。");
            else study.enqueuePhoneRecording(audio);
        });
        setVoiceButton(true);
        studyStatus("手机录音中，点方块结束，最长 30 秒。");
        phoneRecorder.start();
    }

    private Button button(String value, boolean primary) {
        Button view = new Button(this);
        view.setText(value);
        view.setAllCaps(false);
        view.setTextColor(new ColorStateList(new int[][] {new int[] {-android.R.attr.state_enabled}, new int[0]},
                new int[] {0xff79847a, primary ? Color.WHITE : INK}));
        view.setBackgroundTintList(new ColorStateList(
                new int[][] {new int[] {-android.R.attr.state_enabled}, new int[0]},
                new int[] {0xffededf2, primary ? ACCENT : 0xffeeeef6}));
        view.setBackground(surface(Color.WHITE, 16));
        view.setMinHeight(dp(48));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(8);
        view.setLayoutParams(params);
        return view;
    }

    private LinearLayout column() {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        return container;
    }

    private RippleDrawable tapFeedback() {
        return new RippleDrawable(ColorStateList.valueOf(0x164e46a3), null, surface(Color.WHITE, 8));
    }

    private TextView action(String label, android.view.View.OnClickListener click) {
        TextView action = text(label, 14, ACCENT, true);
        action.setMinHeight(dp(48));
        action.setGravity(android.view.Gravity.CENTER);
        action.setPadding(dp(10), 0, dp(10), 0);
        action.setBackground(tapFeedback());
        action.setOnClickListener(click);
        action.setFocusable(true);
        return action;
    }

    private void makeScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(24), dp(22), dp(24));
        scroll.addView(root);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            root.setPadding(dp(22) + insets.getSystemWindowInsetLeft(), dp(24) + insets.getSystemWindowInsetTop(),
                            dp(22) + insets.getSystemWindowInsetRight(), dp(24) + insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        setContentView(scroll);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.addView(text("闪念", 38, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(header);

        LinearLayout composer = column();
        composer.setPadding(dp(14), dp(11), dp(14), dp(10));
        GradientDrawable paper = surface(Color.WHITE, 18);
        paper.setStroke(dp(1), RULE);
        composer.setBackground(paper);
        LinearLayout.LayoutParams composeParams = new LinearLayout.LayoutParams(-1, -2);
        composeParams.topMargin = dp(22);
        root.addView(composer, composeParams);
        studyInput = new EditText(this);
        studyInput.setHint("记下一条闪念…");
        studyInput.setMinLines(2);
        studyInput.setMaxLines(5);
        studyInput.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        studyInput.setBackgroundColor(Color.TRANSPARENT);
        studyInput.setPadding(dp(3), dp(4), dp(3), dp(4));
        studyInput.setTextSize(16);
        studyInput.setTextColor(INK);
        studyInput.setHintTextColor(MUTED);
        studyInput.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(500)});
        composer.addView(studyInput, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout composerActions = new LinearLayout(this);
        composerActions.setGravity(android.view.Gravity.END);
        composer.addView(composerActions, new LinearLayout.LayoutParams(-1, -2));
        voiceButton = composerButton(R.drawable.ic_microphone, "录制闪念", false);
        voiceButton.setOnClickListener(view -> togglePhoneRecording());
        LinearLayout.LayoutParams micSize = new LinearLayout.LayoutParams(dp(48), dp(48));
        micSize.setMarginEnd(dp(8));
        composerActions.addView(voiceButton, micSize);
        ImageButton research = composerButton(R.drawable.ic_organize_thought, "整理闪念", true);
        research.setOnClickListener(view -> {
            hideComposerKeyboard();
            if (study.submitText(studyInput.getText().toString())) studyInput.setText("");
        });
        composerActions.addView(research, new LinearLayout.LayoutParams(dp(48), dp(48)));
        studyProgress = text("长按 Passport 的 OK 键可录音", 13, MUTED, false);
        studyProgress.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        studyProgress.setPadding(dp(2), dp(10), 0, dp(22));
        root.addView(studyProgress);
        root.addView(text("我的闪念", 19, INK, true));
        studyHistory = column();
        root.addView(studyHistory);
        studyChanged();
        ScrollView deviceScroll = new ScrollView(this);
        LinearLayout devicePane = column();
        devicePane.setPadding(dp(22), dp(4), dp(22), dp(20));
        deviceScroll.addView(devicePane);
        deviceShortcut = action("Passport", view -> {
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Passport").setView(deviceScroll)
                    .setPositiveButton("完成", null).create();
            dialog.setOnDismissListener(ignored -> {
                android.view.ViewParent parent = deviceScroll.getParent();
                if (parent instanceof android.view.ViewGroup)
                    ((android.view.ViewGroup) parent).removeView(deviceScroll);
            });
            dialog.show();
        });
        header.addView(deviceShortcut);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(17), dp(18), dp(17));
        card.setBackground(surface(Color.WHITE, 19));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, -2);
        cardParams.topMargin = dp(24);
        cardParams.bottomMargin = dp(10);
        devicePane.addView(card, cardParams);
        status = text("等待连接", 21, INK, true);
        detail = text("第一次使用，请扫描设备并完成蓝牙配对。", 14, MUTED, false);
        card.addView(status);
        card.addView(detail);

        scanButton = button("扫描 Passport", true);
        scanButton.setOnClickListener(view -> { reconnectFailures = 0; startScan(remembered); });
        devicePane.addView(scanButton);
        deviceList = new LinearLayout(this);
        deviceList.setOrientation(LinearLayout.VERTICAL);
        devicePane.addView(deviceList);
        refreshButton = button("刷新设备状态", false);
        refreshButton.setEnabled(false);
        refreshButton.setOnClickListener(view -> query());
        devicePane.addView(refreshButton);
        disconnectButton = button("移除已记住的 Passport", false);
        disconnectButton.setEnabled(remembered != null);
        disconnectButton.setOnClickListener(view -> new AlertDialog.Builder(this)
                .setTitle("移除这台 Passport？")
                .setMessage("App 将停止自动重连。之后可以重新扫描或碰 NFC 连接。")
                .setNegativeButton("取消", null).setPositiveButton("移除", (dialog, which) -> forgetPassport()).show());
        devicePane.addView(disconnectButton);
        Button writeButton = button("恢复 NFC 唤起", false);
        writeButton.setEnabled(NfcAdapter.getDefaultAdapter(this) != null);
        writeButton.setOnClickListener(view -> prepareTag());
        devicePane.addView(writeButton);
        nfcStatus = text("写入一次，即可从手机桌面碰 Passport 打开闪念。", 13, MUTED, false);
        nfcStatus.setPadding(0, dp(13), 0, 0);
        devicePane.addView(nfcStatus);
    }

    void studyStatus(String value) { if (studyProgress != null) studyProgress.setText(value); }

    void allowProcessingNotifications() {
        if (!visible || Build.VERSION.SDK_INT < 33
                || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == android.content.pm.PackageManager.PERMISSION_GRANTED
                || getPreferences(MODE_PRIVATE).getBoolean("processing_notification_prompt", false)) return;
        getPreferences(MODE_PRIVATE).edit().putBoolean("processing_notification_prompt", true).apply();
        requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, 13);
    }

    void studyChanged() {
        if (studyHistory == null) return;
        openSwipeRow = null;
        studyHistory.removeAllViews();
        expandedThoughts.removeIf(id -> study.note(id) == null);
        java.util.List<JSONObject> entries = study.history();
        if (entries.isEmpty()) {
            TextView empty = text("还没有闪念", 15, MUTED, false);
            empty.setPadding(0, dp(20), 0, dp(20));
            studyHistory.addView(empty);
        }
        for (JSONObject deck : entries) {
            String id = deck.optString("id");
            LinearLayout row = column();
            row.setBackgroundColor(BG);
            LinearLayout preview = column();
            preview.setPadding(dp(2), dp(15), dp(2), dp(15));
            preview.setBackground(tapFeedback());
            preview.setFocusable(true);
            row.addView(preview);
            TextView excerpt = text(ThoughtMemory.shortVersion(deck), 16, INK, false);
            excerpt.setMaxLines(3);
            excerpt.setEllipsize(android.text.TextUtils.TruncateAt.END);
            preview.addView(excerpt);
            long updated = deck.optLong("updated");
            String date = updated > 0 ? android.text.format.DateUtils.formatDateTime(this, updated,
                    android.text.format.DateUtils.FORMAT_SHOW_DATE) : "";
            String meta = deck.optBoolean("pinned") ? (date.isEmpty() ? "已置顶" : "已置顶 · " + date) : date;
            if (!meta.isEmpty()) {
                TextView caption = text(meta, 12, MUTED, false);
                caption.setPadding(0, dp(6), 0, 0);
                preview.addView(caption);
            }
            LinearLayout detail = thoughtDetails(deck);
            row.addView(detail);
            detail.setVisibility(expandedThoughts.contains(id) ? android.view.View.VISIBLE : android.view.View.GONE);
            if (Build.VERSION.SDK_INT >= 30)
                preview.setStateDescription(expandedThoughts.contains(id) ? "已展开" : "已收起");
            LinearLayout rail = new LinearLayout(this);
            ThoughtSwipeRow swipe = new ThoughtSwipeRow(this, row, rail, dp(216), dp(55), this::revealSwipeRow);
            android.view.View.OnClickListener toggleDetails = view -> {
                swipe.close();
                boolean expanded = expandedThoughts.remove(id);
                if (!expanded) expandedThoughts.add(id);
                detail.setVisibility(expanded ? android.view.View.GONE : android.view.View.VISIBLE);
                if (Build.VERSION.SDK_INT >= 30) preview.setStateDescription(expanded ? "已收起" : "已展开");
            };
            preview.setOnClickListener(toggleDetails);
            preview.setOnLongClickListener(view -> swipe.toggleActions());
            detail.setOnClickListener(toggleDetails);
            swipeAction(rail, deck.optBoolean("pinned") ? "取消置顶" : "置顶", 0xffeae7f8, ACCENT,
                    () -> study.togglePinnedNote(id));
            swipeAction(rail, "编辑", 0xffe9ebf2, INK, () -> { swipe.close(); editThought(id); });
            swipeAction(rail, "删除", 0xfffae6ea, 0xff952f46, () -> {
                swipe.close();
                new AlertDialog.Builder(this).setTitle("删除这条闪念？").setMessage(ThoughtMemory.shortVersion(deck))
                        .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, choice) -> {
                            expandedThoughts.remove(id);
                            study.deleteNote(id);
                        }).show();
            });
            studyHistory.addView(swipe);
            android.view.View separator = new android.view.View(this);
            separator.setBackgroundColor(RULE);
            studyHistory.addView(separator, new LinearLayout.LayoutParams(-1, dp(1)));
        }
    }

    private void revealSwipeRow(ThoughtSwipeRow row) {
        if (openSwipeRow != null && openSwipeRow != row) openSwipeRow.close();
        openSwipeRow = row;
    }

    private void swipeAction(LinearLayout rail, String label, int color, int ink, Runnable click) {
        TextView item = text(label, 13, ink, true);
        item.setGravity(android.view.Gravity.CENTER);
        item.setBackground(new RippleDrawable(ColorStateList.valueOf(0x20000000),
                new android.graphics.drawable.ColorDrawable(color), null));
        item.setFocusable(true);
        item.setOnClickListener(view -> click.run());
        rail.addView(item, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private LinearLayout thoughtDetails(JSONObject note) {
        LinearLayout detail = column();
        detail.setPadding(dp(9), dp(1), dp(9), dp(16));
        String detailText = ThoughtChecklist.detailBody(note);
        if (!detailText.isEmpty()) {
            TextView body = text(detailText, 17, INK, false);
            body.setLineSpacing(dp(6), 1f);
            detail.addView(body);
        }
        JSONArray items = ThoughtChecklist.items(note);
        if (items.length() > 0) detail.addView(text(ThoughtChecklist.title(note), 17, INK, true));
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String noteId = note.optString("id"), itemId = item.optString("id");
            boolean done = item.optBoolean("done");
            LinearLayout row = new LinearLayout(this);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            android.widget.CheckBox mark = new android.widget.CheckBox(this);
            mark.setButtonDrawable(R.drawable.checklist_mark);
            mark.setChecked(done);
            mark.setButtonTintList(ColorStateList.valueOf(done ? MUTED : ACCENT));
            mark.setContentDescription((done ? "撤销完成 " : "完成 ") + item.optString("text"));
            row.addView(mark, new LinearLayout.LayoutParams(dp(48), dp(48)));
            TextView label = text(item.optString("text"), 17, done ? MUTED : INK, false);
            if (done) label.setPaintFlags(label.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
            label.setMinHeight(dp(44));
            label.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            mark.setOnCheckedChangeListener((view, checked) -> {
                if (study.editChecklist(noteId, itemId, checked ? ThoughtChecklist.COMPLETE : ThoughtChecklist.REOPEN))
                    study.openOnPassport(noteId);
            });
            row.addView(action("删除", view -> new AlertDialog.Builder(this).setTitle("删除这项待办？")
                    .setMessage(item.optString("text")).setNegativeButton("取消", null)
                    .setPositiveButton("删除", (dialog, which) -> {
                        if (study.editChecklist(noteId, itemId, ThoughtChecklist.DELETE)) study.openOnPassport(noteId);
                    }).show()));
            detail.addView(row);
        }
        java.text.DateFormat date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,
                java.text.DateFormat.SHORT);
        JSONArray reminders = note.optJSONArray("reminders");
        for (int i = 0; reminders != null && i < reminders.length(); i++) {
            long epoch = reminders.optLong(i);
            if (epoch * 1000 <= System.currentTimeMillis()) continue;
            TextView reminder = text("Passport 提醒 · " + date.format(new java.util.Date(epoch * 1000)), 13, ACCENT, false);
            reminder.setPadding(0, dp(8), 0, 0);
            detail.addView(reminder);
        }
        JSONArray sources = note.optJSONArray("sources");
        for (int i = 0; sources != null && i < sources.length(); i++) {
            JSONObject source = sources.optJSONObject(i);
            if (source == null || !source.optString("url").startsWith("https://")) continue;
            detail.addView(action("[" + source.optInt("id") + "] " + ThoughtPlainText.clean(source.optString("title")), view -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(source.optString("url")))); }
                catch (android.content.ActivityNotFoundException ignored) { studyStatus("手机没有可以打开来源的浏览器。"); }
            }));
        }
        detail.addView(action("在 Passport 打开", view -> {
            if (supportsStudy()) study.openOnPassport(note.optString("id"));
            else studyStatus("请先连接 Passport。");
        }), new LinearLayout.LayoutParams(-2, -2));
        return detail;
    }

    private void editThought(String id) {
        JSONObject note = study.note(id);
        if (note == null) return;
        ScrollView scroll = new ScrollView(this);
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(22), dp(10), dp(22), dp(16));
        scroll.addView(fields);
        EditText summary = thoughtField(fields, "Passport 简短版", ThoughtMemory.shortVersion(note), 2);
        EditText body = thoughtField(fields, "手机完整版", ThoughtMemory.fullVersion(note), 4);
        AlertDialog editor = new AlertDialog.Builder(this).setTitle("编辑闪念").setView(scroll)
                .setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        editor.show();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (ThoughtPlainText.clean(body.getText().toString()).isEmpty()) {
                body.setError("请输入完整版内容");
                return;
            }
            try {
                expandedThoughts.add(id);
                if (study.editNote(id, body.getText().toString(), summary.getText().toString())) {
                    editor.dismiss();
                } else {
                    expandedThoughts.remove(id);
                    editor.dismiss();
                    studyStatus("这条闪念已删除。");
                }
            } catch (org.json.JSONException e) { studyStatus("无法保存闪念。"); }
        });
    }

    private EditText thoughtField(LinearLayout fields, String label, String value, int lines) {
        EditText field = new EditText(this);
        field.setId(android.view.View.generateViewId());
        TextView caption = text(label, 14, MUTED, false);
        caption.setLabelFor(field.getId());
        fields.addView(caption);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        field.setMinLines(lines);
        field.setGravity(android.view.Gravity.TOP);
        field.setText(value);
        fields.addView(field);
        return field;
    }

    private void addCardFormat(LinearLayout content, JSONObject card) {
        JSONObject table = card.optJSONObject("table"), math = card.optJSONObject("formula");
        JSONArray diagram = card.optJSONArray("diagram");
        if (table != null) {
            JSONArray heads = table.optJSONArray("headers"), rows = table.optJSONArray("rows");
            if (heads == null || rows == null) return;
            for (int i = 0; i <= rows.length(); i++) {
                JSONArray cells = i == 0 ? heads : rows.optJSONArray(i - 1);
                if (cells == null) continue;
                LinearLayout row = new LinearLayout(this);
                row.setBackgroundColor(i == 0 ? 0xffdfe9e2 : i % 2 == 0 ? 0xfff4f5f0 : Color.WHITE);
                for (int j = 0; j < cells.length(); j++) {
                    TextView cell = text(cells.optString(j), 13, INK, i == 0);
                    cell.setPadding(dp(4), dp(6), dp(4), dp(6));
                    row.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
                }
                content.addView(row);
            }
        } else if (math != null) {
            String expression = math.optString("expression");
            if (expression.isEmpty()) expression = math.optString("left") + " (" + math.optString("numerator")
                    + ") / (" + math.optString("denominator") + ") " + math.optString("right");
            content.addView(text(expression, 20, INK, true));
        } else if (card.has("image")) {
            try {
                byte[] data = android.util.Base64.decode(card.optString("image"), android.util.Base64.DEFAULT);
                ImageView image = new ImageView(this);
                image.setAdjustViewBounds(true);
                image.setMaxHeight(dp(180));
                image.setImageBitmap(BitmapFactory.decodeByteArray(data, 0, data.length));
                content.addView(image, new LinearLayout.LayoutParams(-1, -2));
                content.addView(text(card.optString("caption"), 13, MUTED, false));
            } catch (IllegalArgumentException ignored) {}
        } else if (diagram != null) {
            StringBuilder flow = new StringBuilder();
            for (int i = 0; i < diagram.length(); i++) {
                if (i != 0) flow.append(" → ");
                flow.append(diagram.optString(i));
            }
            content.addView(text(flow.toString(), 15, INK, true));
        }
    }

    private void show(String title, String explanation) {
        status.setText(title);
        detail.setText(explanation);
        deviceShortcut.setText(verified ? "Passport · 已连接" : "Passport");
    }
}
