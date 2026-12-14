package io.github.passportlink.test;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.os.PowerManager;

/** Keep the paired BLE transport alive independently of the activity. */
public final class PassportService extends Service {
    private static final String CHANNEL = "passport-connection";
    private static PassportService active;
    private PowerManager.WakeLock processing;
    private PassportLink passport;

    static boolean begin(Context context) {
        try {
            context.startForegroundService(new Intent(context, PassportService.class));
            return true;
        } catch (IllegalStateException | SecurityException e) {
            return false;
        }
    }

    static boolean beginProcessing() {
        if (active == null) return false;
        active.processing.acquire(60 * 60 * 1000L);
        return true;
    }

    static void endProcessing() {
        if (active != null && active.processing.isHeld()) active.processing.release();
    }

    @Override public void onCreate() {
        super.onCreate();
        passport = PassportLink.get(this);
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Passport 后台接收", NotificationManager.IMPORTANCE_LOW));
        processing = getSystemService(PowerManager.class).newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "Passport:ReceiveThought");
        processing.setReferenceCounted(false);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!passport.permitted() || !passport.backgroundEnabled() || passport.remembered() == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent target = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle("Passport 后台接收已开启")
                .setContentText("设备在附近时自动连接并整理闪念")
                .setContentIntent(target).setOnlyAlertOnce(true).setOngoing(true).build();
        try {
            startForeground(2, notification);
        } catch (IllegalStateException | SecurityException e) {
            stopSelf();
            return START_NOT_STICKY;
        }
        active = this;
        passport.serviceState(true);
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        if (active == this) {
            endProcessing();
            active = null;
        }
        passport.serviceState(false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
