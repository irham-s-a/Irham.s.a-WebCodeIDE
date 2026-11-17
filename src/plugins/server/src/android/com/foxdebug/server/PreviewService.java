package com.foxdebug.server;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * Foreground service ringan yang hanya hidup selama server preview berjalan.
 * Tanpanya Android dapat membekukan proses app yang tidak terlihat (mis. saat Chrome
 * di depan), sehingga server tidak menjawab dan halaman di Chrome menggantung.
 */
public class PreviewService extends Service {

  private static final String TAG = "PreviewService";
  private static final String CHANNEL_ID = "webcode_preview_server";
  private static final int NOTIFICATION_ID = 7421;
  /** ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE (API 34). */
  private static final int TYPE_SPECIAL_USE = 0x40000000;

  /** Menjalankan service; tidak pernah melempar (server tetap jalan tanpanya). */
  static void start(Context context) {
    try {
      Intent intent = new Intent(context, PreviewService.class);
      if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
      else context.startService(intent);
    } catch (Throwable t) {
      Log.w(TAG, "Tidak bisa menjalankan service preview", t);
    }
  }

  static void stop(Context context) {
    try {
      context.stopService(new Intent(context, PreviewService.class));
    } catch (Throwable t) {
      Log.w(TAG, "Tidak bisa menghentikan service preview", t);
    }
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    try {
      NotificationManager nm = (NotificationManager) getSystemService(
        Context.NOTIFICATION_SERVICE
      );
      Notification.Builder builder;
      if (Build.VERSION.SDK_INT >= 26) {
        if (nm != null) {
          nm.createNotificationChannel(
            new NotificationChannel(
              CHANNEL_ID,
              "Server preview",
              NotificationManager.IMPORTANCE_LOW
            )
          );
        }
        builder = new Notification.Builder(this, CHANNEL_ID);
      } else {
        builder = new Notification.Builder(this);
      }
      builder
        .setContentTitle("Server preview berjalan")
        .setContentText("WebCode IDE menyajikan proyekmu ke browser")
        .setSmallIcon(android.R.drawable.ic_menu_view)
        .setOngoing(true);
      Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
      if (launch != null) {
        int piFlags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        builder.setContentIntent(PendingIntent.getActivity(this, 0, launch, piFlags));
      }
      Notification notification = builder.build();
      if (Build.VERSION.SDK_INT >= 34) {
        startForeground(NOTIFICATION_ID, notification, TYPE_SPECIAL_USE);
      } else {
        startForeground(NOTIFICATION_ID, notification);
      }
    } catch (Throwable t) {
      // Tanpa foreground service server tetap berfungsi; hentikan diri.
      Log.w(TAG, "Gagal masuk mode foreground", t);
      stopSelf();
    }
    return START_NOT_STICKY;
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
