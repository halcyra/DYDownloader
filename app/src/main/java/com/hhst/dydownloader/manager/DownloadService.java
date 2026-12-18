package com.hhst.dydownloader.manager;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;
import androidx.core.app.NotificationCompat;
import com.hhst.dydownloader.MainActivity;
import com.hhst.dydownloader.R;

public final class DownloadService extends Service {
  private static final String CHANNEL = "downloads";

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      getSystemService(NotificationManager.class)
          .createNotificationChannel(
              new NotificationChannel(
                  CHANNEL, getString(R.string.download_channel), NotificationManager.IMPORTANCE_LOW));
    }
    PendingIntent open = PendingIntent.getActivity(
        this, 0, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        PendingIntent.FLAG_IMMUTABLE);
    try {
      startForeground(
          1,
          new NotificationCompat.Builder(this, CHANNEL)
              .setSmallIcon(R.drawable.ic_download)
              .setContentTitle(getString(R.string.app_name))
              .setContentText(getString(R.string.download_ongoing))
              .setContentIntent(open)
              .setOngoing(true)
              .setOnlyAlertOnce(true)
              .setProgress(0, 0, true)
              .build());
    } catch (IllegalStateException | SecurityException e) {
      Log.w("DownloadService", "Foreground promotion unavailable", e);
      stopSelf(startId);
    }

    // A sticky restart can arrive before any Activity has restored the persisted queue.
    DownloadQueue.ensureInitialized(this);
    Download.getInstance().processQueue(() -> stopSelf(startId));
    return START_STICKY;
  }

  @Override
  public void onTimeout(int startId, int fgsType) {
    stopSelf();
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
