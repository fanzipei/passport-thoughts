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

public final class ThoughtWorkService extends Service {
    private static final String CHANNEL = "thought-processing";
    private static ThoughtWorkService active;
    private PowerManager.WakeLock wakeLock;
    private PendingIntent target;

    static boolean begin(Context context) {
        if (PassportService.beginProcessing()) return true;
        try {
            context.startForegroundService(new Intent(context, ThoughtWorkService.class));
            return true;
        } catch (IllegalStateException | SecurityException e) {
            return false;
        }
    }

    static void end(Context context) {
        PassportService.endProcessing();
        context.stopService(new Intent(context, ThoughtWorkService.class));
    }

    static void progress(String message) {
        if (active != null) active.getSystemService(NotificationManager.class).notify(1, active.notification(message));
    }

    private Notification notification(String message) {
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle("闪念处理").setContentText(message)
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(target).setProgress(0, 0, true).build();
    }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "闪念处理", NotificationManager.IMPORTANCE_LOW));
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        target = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        startForeground(1, notification("切到后台后也会继续处理"));
        active = this;
        PowerManager power = getSystemService(PowerManager.class);
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Passport:ThoughtProcessing");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire(60 * 60 * 1000L);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_NOT_STICKY; }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onTimeout(int startId, int type) { stopSelf(); }

    @Override public void onDestroy() {
        if (active == this) active = null;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
