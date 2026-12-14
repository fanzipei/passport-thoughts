package io.github.passportlink.test;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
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
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int PERMISSIONS = 30;
    private static final int MIC_PERMISSION = 31;
    private static final int BG = 0xfffafafb;
    private static final int INK = 0xff191a23;
    private static final int MUTED = 0xff636577;
    private static final int ACCENT = 0xff4e46a3;
    private static final int RULE = 0xffe9e9f0;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicInteger writingTag = new AtomicInteger();
    private int tagWriteId;
    private PassportLink passport;
    private ThoughtSession thoughtSession;
    private TextView status, detail, nfcStatus;
    private LinearLayout deviceList;
    private Button scanButton, refreshButton, disconnectButton;
    private boolean visible;
    private LinearLayout thoughtHistory;
    private final Set<String> expandedThoughts = new HashSet<>();
    private ThoughtSwipeRow openSwipeRow;
    private TextView thoughtProgress;
    private TextView deviceShortcut;
    private EditText thoughtInput;
    private ImageButton voiceButton;
    private PhoneThoughtRecorder phoneRecorder;
    private boolean discardPhoneRecording;
    private String pendingPermissionTarget;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        passport = PassportLink.get(this);
        thoughtSession = passport.thoughtSession;
        makeScreen();
        passport.attach(this);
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
            thoughtStatus("离开录音页面，已取消本次录音。");
        }
        passport.pause(this);
        cancelTagWriter();
    }

    @Override public void onResume() {
        super.onResume();
        visible = true;
        passport.resume(this);
    }

    @Override public void onDestroy() {
        passport.detach(this);
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void acceptTag(Intent intent) {
        if (!NfcAdapter.ACTION_NDEF_DISCOVERED.equals(intent.getAction())) return;
        String uri = intent.getDataString();
        boolean launchOnly = PassportProtocol.NFC_LAUNCH_URI.equals(uri);
        String target = launchOnly ? passport.remembered() : PassportProtocol.parseTagUri(uri);
        if ((!launchOnly && target == null) || intent.getParcelableExtra(NfcAdapter.EXTRA_TAG) == null) {
            show("标签无法识别", "请用本 App 写入一张 Passport 配对标签。");
            return;
        }
        nfcStatus.setText("已通过 NFC 打开闪念。");
        if (target == null) return;
        passport.openTag(target);
    }

    void requestBluetooth(String target) {
        pendingPermissionTarget = target;
        requestPermissions(Build.VERSION.SDK_INT >= 31
                ? new String[] {Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                : new String[] {Manifest.permission.ACCESS_FINE_LOCATION}, PERMISSIONS);
    }

    void clearDevices() { deviceList.removeAllViews(); }

    void deviceFound(String address, Runnable connect) {
        Button row = button("Passport Voice  ·  " + address, false);
        row.setOnClickListener(view -> connect.run());
        deviceList.addView(row);
    }

    void setDeviceButtons(boolean refresh, boolean remove) {
        refreshButton.setEnabled(refresh);
        disconnectButton.setEnabled(remove);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == MIC_PERMISSION) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                startPhoneRecording();
            else thoughtStatus("请允许麦克风权限后再录音。");
            return;
        }
        if (code != PERMISSIONS) return;
        String target = pendingPermissionTarget;
        pendingPermissionTarget = null;
        if (passport.permitted()) { passport.ensureBackground(); passport.scan(target); }
        else show("缺少蓝牙权限", "请允许附近设备权限，再扫描或重新碰一下标签。");
    }

    private void prepareTag() {
        NfcAdapter nfc = NfcAdapter.getDefaultAdapter(this);
        if (nfc == null || !nfc.isEnabled()) {
            nfcStatus.setText("请先打开手机 NFC。");
            return;
        }
        String uri = PassportProtocol.tagUri(passport.tagAddress());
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
                .hideSoftInputFromWindow(thoughtInput.getWindowToken(), 0);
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
            thoughtSession.prepareRecordingProcessing();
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
            if (audio == null) thoughtStatus("无法录音，请检查麦克风权限或稍后重试。");
            else thoughtSession.enqueuePhoneRecording(audio);
        });
        setVoiceButton(true);
        thoughtStatus("手机录音中，点方块结束，最长 30 秒。");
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
        thoughtInput = new EditText(this);
        thoughtInput.setHint("记下一条闪念…");
        thoughtInput.setMinLines(2);
        thoughtInput.setMaxLines(5);
        thoughtInput.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        thoughtInput.setBackgroundColor(Color.TRANSPARENT);
        thoughtInput.setPadding(dp(3), dp(4), dp(3), dp(4));
        thoughtInput.setTextSize(16);
        thoughtInput.setTextColor(INK);
        thoughtInput.setHintTextColor(MUTED);
        thoughtInput.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(500)});
        composer.addView(thoughtInput, new LinearLayout.LayoutParams(-1, -2));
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
            if (thoughtSession.submitText(thoughtInput.getText().toString())) thoughtInput.setText("");
        });
        composerActions.addView(research, new LinearLayout.LayoutParams(dp(48), dp(48)));
        thoughtProgress = text("长按 Passport 的 OK 键可录音", 13, MUTED, false);
        thoughtProgress.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        thoughtProgress.setPadding(dp(2), dp(10), 0, dp(22));
        root.addView(thoughtProgress);
        root.addView(text("我的闪念", 19, INK, true));
        thoughtHistory = column();
        root.addView(thoughtHistory);
        thoughtChanged();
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
        scanButton.setOnClickListener(view -> passport.scan(passport.remembered()));
        devicePane.addView(scanButton);
        deviceList = new LinearLayout(this);
        deviceList.setOrientation(LinearLayout.VERTICAL);
        devicePane.addView(deviceList);
        refreshButton = button("刷新设备状态", false);
        refreshButton.setEnabled(false);
        refreshButton.setOnClickListener(view -> passport.query());
        devicePane.addView(refreshButton);
        android.widget.Switch background = new android.widget.Switch(this);
        background.setText("后台接收并整理闪念");
        background.setMinHeight(dp(48));
        background.setChecked(passport.backgroundEnabled());
        background.setOnCheckedChangeListener((button, checked) -> passport.setBackgroundEnabled(checked));
        devicePane.addView(background);
        disconnectButton = button("移除已记住的 Passport", false);
        disconnectButton.setEnabled(passport.remembered() != null);
        disconnectButton.setOnClickListener(view -> new AlertDialog.Builder(this)
                .setTitle("移除这台 Passport？")
                .setMessage("App 将停止自动重连。之后可以重新扫描或碰 NFC 连接。")
                .setNegativeButton("取消", null).setPositiveButton("移除", (dialog, which) -> passport.forgetPassport()).show());
        devicePane.addView(disconnectButton);
        Button writeButton = button("恢复 NFC 唤起", false);
        writeButton.setEnabled(NfcAdapter.getDefaultAdapter(this) != null);
        writeButton.setOnClickListener(view -> prepareTag());
        devicePane.addView(writeButton);
        nfcStatus = text("写入一次，即可从手机桌面碰 Passport 打开闪念。", 13, MUTED, false);
        nfcStatus.setPadding(0, dp(13), 0, 0);
        devicePane.addView(nfcStatus);
    }

    void thoughtStatus(String value) { if (thoughtProgress != null) thoughtProgress.setText(value); }

    void allowProcessingNotifications() {
        if (!visible || Build.VERSION.SDK_INT < 33
                || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == android.content.pm.PackageManager.PERMISSION_GRANTED
                || getPreferences(MODE_PRIVATE).getBoolean("processing_notification_prompt", false)) return;
        getPreferences(MODE_PRIVATE).edit().putBoolean("processing_notification_prompt", true).apply();
        requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, 13);
    }

    void thoughtChanged() {
        if (thoughtHistory == null) return;
        openSwipeRow = null;
        thoughtHistory.removeAllViews();
        expandedThoughts.removeIf(id -> thoughtSession.note(id) == null);
        java.util.List<JSONObject> entries = thoughtSession.history();
        if (entries.isEmpty()) {
            TextView empty = text("还没有闪念", 15, MUTED, false);
            empty.setPadding(0, dp(20), 0, dp(20));
            thoughtHistory.addView(empty);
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
            TextView excerpt = text("", 16, INK, false);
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
            Runnable render = () -> {
                boolean expanded = expandedThoughts.contains(id);
                excerpt.setText(ThoughtChecklist.phoneText(deck, expanded));
                excerpt.setMaxLines(expanded ? Integer.MAX_VALUE : 3);
                excerpt.setEllipsize(expanded ? null : android.text.TextUtils.TruncateAt.END);
                excerpt.setLineSpacing(expanded ? dp(5) : 0, 1f);
                detail.setVisibility(expanded ? android.view.View.VISIBLE : android.view.View.GONE);
                if (Build.VERSION.SDK_INT >= 30) preview.setStateDescription(expanded ? "已展开" : "已收起");
            };
            render.run();
            LinearLayout rail = new LinearLayout(this);
            ThoughtSwipeRow swipe = new ThoughtSwipeRow(this, row, rail, dp(216), dp(55), this::revealSwipeRow);
            android.view.View.OnClickListener toggleDetails = view -> {
                swipe.close();
                if (!expandedThoughts.remove(id)) expandedThoughts.add(id);
                render.run();
            };
            preview.setOnClickListener(toggleDetails);
            preview.setOnLongClickListener(view -> swipe.toggleActions());
            detail.setOnClickListener(toggleDetails);
            swipeAction(rail, deck.optBoolean("pinned") ? "取消置顶" : "置顶", 0xffeae7f8, ACCENT,
                    () -> thoughtSession.togglePinnedNote(id));
            swipeAction(rail, "编辑", 0xffe9ebf2, INK, () -> { swipe.close(); editThought(id); });
            swipeAction(rail, "删除", 0xfffae6ea, 0xff952f46, () -> {
                swipe.close();
                new AlertDialog.Builder(this).setTitle("删除这条闪念？").setMessage(ThoughtMemory.shortVersion(deck))
                        .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, choice) -> {
                            expandedThoughts.remove(id);
                            thoughtSession.deleteNote(id);
                        }).show();
            });
            thoughtHistory.addView(swipe);
            android.view.View separator = new android.view.View(this);
            separator.setBackgroundColor(RULE);
            thoughtHistory.addView(separator, new LinearLayout.LayoutParams(-1, dp(1)));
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
        JSONArray items = ThoughtChecklist.phoneItems(note);
        String detailText = items.length() > 0 ? ThoughtChecklist.detailBody(note) : "";
        if (!detailText.isEmpty()) {
            TextView body = text(detailText, 17, INK, false);
            body.setLineSpacing(dp(6), 1f);
            detail.addView(body);
        }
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
                if (thoughtSession.editChecklist(noteId, itemId, checked ? ThoughtChecklist.COMPLETE : ThoughtChecklist.REOPEN))
                    thoughtSession.openOnPassport(noteId);
            });
            row.addView(action("删除", view -> new AlertDialog.Builder(this).setTitle("删除这项待办？")
                    .setMessage(item.optString("text")).setNegativeButton("取消", null)
                    .setPositiveButton("删除", (dialog, which) -> {
                        if (thoughtSession.editChecklist(noteId, itemId, ThoughtChecklist.DELETE)) thoughtSession.openOnPassport(noteId);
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
                catch (android.content.ActivityNotFoundException ignored) { thoughtStatus("手机没有可以打开来源的浏览器。"); }
            }));
        }
        if (detail.getChildCount() == 0) detail.setPadding(0, 0, 0, 0);
        return detail;
    }

    private void editThought(String id) {
        JSONObject current = thoughtSession.note(id);
        if (current == null) return;
        final JSONObject note;
        try { note = new JSONObject(current.toString()); }
        catch (org.json.JSONException e) { thoughtStatus("无法读取闪念。"); return; }
        ScrollView scroll = new ScrollView(this);
        LinearLayout fields = column();
        fields.setPadding(dp(20), dp(10), dp(20), dp(12));
        scroll.addView(fields);
        JSONArray items = ThoughtChecklist.items(note);
        boolean list = items.length() > 1 || (items.length() == 1 &&
                (note.optBoolean("task_editor") || ThoughtChecklist.detailBody(note).isEmpty()));
        EditText body = list ? null : thoughtInput(ThoughtChecklist.phoneText(note, true), 5);
        LinearLayout rows = column();
        if (list) {
            fields.addView(rows);
            for (int i = 0; i < items.length(); i++) addTaskField(rows, items.optJSONObject(i));
            fields.addView(action("＋ 添加一项", view -> {
                if (rows.getChildCount() < 50) addTaskField(rows, null).requestFocus();
                else thoughtStatus("每条清单最多 50 项。");
            }));
        } else fields.addView(body);
        AlertDialog editor = new AlertDialog.Builder(this).setTitle(list ? "编辑待办" : "编辑闪念").setView(scroll)
                .setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        editor.show();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                JSONArray tasks = list ? new JSONArray() : null;
                String content = list ? "" : ThoughtPlainText.clean(body.getText().toString());
                if (!list && content.isEmpty()) { body.setError("请输入内容"); return; }
                for (int i = 0; i < rows.getChildCount(); i++) {
                    LinearLayout row = (LinearLayout) rows.getChildAt(i);
                    android.widget.CheckBox mark = (android.widget.CheckBox) row.getChildAt(0);
                    EditText input = (EditText) row.getChildAt(1);
                    String label = ThoughtPlainText.clean(input.getText().toString());
                    if (label.isEmpty()) { input.setError("请输入待办内容"); input.requestFocus(); return; }
                    JSONObject old = (JSONObject) row.getTag();
                    JSONObject task = old == null ? new JSONObject().put("id", java.util.UUID.randomUUID().toString())
                            : new JSONObject(old.toString());
                    tasks.put(task.put("text", label).put("done", mark.isChecked()));
                }
                expandedThoughts.add(id);
                if (!thoughtSession.editNote(note, content, tasks)) {
                    expandedThoughts.remove(id);
                    thoughtStatus("这条闪念已更新或删除，请重新打开。");
                }
                editor.dismiss();
            } catch (org.json.JSONException e) { thoughtStatus("无法保存闪念。"); }
        });
    }

    private EditText addTaskField(LinearLayout rows, JSONObject item) {
        LinearLayout row = new LinearLayout(this);
        row.setTag(item);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        android.widget.CheckBox done = new android.widget.CheckBox(this);
        done.setChecked(item != null && item.optBoolean("done"));
        done.setContentDescription("已完成");
        row.addView(done);
        EditText field = thoughtInput(item == null ? "" : item.optString("text"), 1);
        field.setHint("待办内容");
        row.addView(field, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(action("移除", view -> {
            if (rows.getChildCount() > 1) rows.removeView(row);
            else field.setError("至少保留一项");
        }));
        rows.addView(row);
        return field;
    }

    private EditText thoughtInput(String value, int lines) {
        EditText field = new EditText(this);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        field.setMinLines(lines);
        field.setGravity(android.view.Gravity.TOP);
        field.setText(value);
        return field;
    }

    void show(String title, String explanation) {
        status.setText(title);
        detail.setText(explanation);
        deviceShortcut.setText(passport.verified() ? "Passport · 已连接" : "Passport");
    }
}
