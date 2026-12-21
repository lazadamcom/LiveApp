
package com.liveapp.sharer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;
import android.widget.Toast;

public class ScreenCaptureService extends Service {

    private static final String CHANNEL_ID =
            "liveapp_screen_sharing";

    private static final int NOTIFICATION_ID = 1001;

    private WebRTCManager webRTCManager;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "LiveApp Screen Sharing",
                    NotificationManager.IMPORTANCE_LOW
            );

            NotificationManager manager =
                    getSystemService(NotificationManager.class);

            manager.createNotificationChannel(channel);
        }
    }

    private Notification createNotification() {
        Notification.Builder builder;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }

        return builder
                .setContentTitle("LiveApp")
                .setContentText("Screen sharing session is active")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build();
    }

    @Override
    public int onStartCommand(
            Intent intent,
            int flags,
            int startId
    ) {
        if (intent == null || webRTCManager != null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        int resultCode = intent.getIntExtra("resultCode", 0);

        Intent permissionData;

        if (Build.VERSION.SDK_INT >= 33) {
            permissionData = intent.getParcelableExtra(
                    "data",
                    Intent.class
            );
        } else {
            permissionData = intent.getParcelableExtra("data");
        }

        if (resultCode != android.app.Activity.RESULT_OK
                || permissionData == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification notification = createNotification();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            );
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }

        try {
            webRTCManager = new WebRTCManager();

            webRTCManager.startCapture(this, permissionData);

            Toast.makeText(
                    this,
                    "LiveApp screen capture started.",
                    Toast.LENGTH_LONG
            ).show();

        } catch (Exception e) {
            Log.e("LiveApp", "WebRTC capture failed", e);

            Toast.makeText(
                    this,
                    "Unable to start screen capture.",
                    Toast.LENGTH_LONG
            ).show();

            stopSelf();
        }

        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (webRTCManager != null) {
            webRTCManager.stopCapture();
            webRTCManager = null;
        }

        stopForeground(true);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
