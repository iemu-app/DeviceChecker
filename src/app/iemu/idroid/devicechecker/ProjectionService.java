// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * The foreground service a screen capture needs: Android turns the person's
 * consent into a MediaProjection only while the app runs a foreground service
 * of the mediaProjection type. The screen capture check starts it after the
 * consent and stops it when the capture ends; it does nothing else. It is
 * started as an ordinary service while DeviceChecker is on screen, so a
 * refused startForeground stops it instead of crashing the app.
 */
public final class ProjectionService extends Service {
    private static final String CHANNEL = "capture";
    private static final int ID = 2;
    private static volatile CompletableFuture<Void> sForeground;

    /** Starts the service and waits until it is in the foreground; throws what startForeground threw. */
    public static void start(Context context, long timeoutMs) throws Exception {
        CompletableFuture<Void> foreground = new CompletableFuture<>();
        sForeground = foreground;
        context.startService(new Intent(context, ProjectionService.class));
        try {
            foreground.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw e;
        }
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, ProjectionService.class));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        CompletableFuture<Void> foreground = sForeground;
        try {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.capture_channel),
                    NotificationManager.IMPORTANCE_LOW));
            Notification notification = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(getString(R.string.notification_title))
                    .setContentText(getString(R.string.capture_notification_text))
                    .setOngoing(true)
                    .build();
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            if (foreground != null) foreground.complete(null);
        } catch (RuntimeException e) {
            if (foreground != null) foreground.completeExceptionally(e);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
