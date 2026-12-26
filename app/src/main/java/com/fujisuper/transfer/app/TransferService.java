package com.fujisuper.transfer.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

import com.fujisuper.transfer.R;

/** Keeps the process in the foreground while photos are being downloaded; shows a quiet progress notification. */
public final class TransferService extends Service {
    private static final String CHANNEL = "transfer";
    private static final int NOTIF_ID = 41;
    private DownloadManager.Listener listener;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "照片传输", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.enableVibration(false);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
        listener = new DownloadManager.Listener() {
            @Override
            public void onDownloadChanged() {
                onStateChanged();
            }
        };
        DownloadManager.get().addListener(listener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(NOTIF_ID, build());
        } catch (RuntimeException ignored) {
        }
        DownloadManager.State s = DownloadManager.get().snapshot();
        if (!s.active && s.finished) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void onStateChanged() {
        DownloadManager.State s = DownloadManager.get().snapshot();
        if (!s.active && s.finished) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(NOTIF_ID, build());
            } catch (RuntimeException ignored) {
            }
        }
    }

    private Notification build() {
        DownloadManager.State s = DownloadManager.get().snapshot();
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String title;
        if (s.cancelling) title = "正在取消传输…";
        else if (s.active) title = s.phase;
        else if (s.error != null) title = "传输中断";
        else title = "照片传输完成";

        StringBuilder text = new StringBuilder();
        if (s.total > 0) text.append("第 ").append(Math.min(s.done + 1, s.total)).append(" / ").append(s.total).append(" 张");
        if (s.currentName != null && !s.currentName.isEmpty()) text.append(" · ").append(s.currentName);

        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_transfer)
                .setContentTitle(title)
                .setContentText(text.toString())
                .setContentIntent(pi)
                .setOngoing(s.active)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS);
        if (s.total > 0) {
            b.setProgress(100, Math.round(100 * s.fraction()), false);
        }
        return b.build();
    }

    @Override
    public void onDestroy() {
        if (listener != null) DownloadManager.get().removeListener(listener);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
