package com.example.homefirealarm;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import org.json.JSONObject;

import java.util.ArrayList;

public class FireAlarmService extends Service implements MqttHelper.MqttListener {

    private static final String TAG = "FireAlarmService";

    private static final String MONITOR_CHANNEL_ID = "FireAlarmMonitor";
    private static final String ALERT_CHANNEL_ID = "FireAlarmAlerts";

    private static final int SERVICE_NOTIFICATION_ID = 1001;
    private static final int WARNING_NOTIFICATION_ID = 1002;
    private static final int FIRE_NOTIFICATION_ID = 1003;
    private static final int EMERGENCY_NOTIFICATION_ID = 1004;

    private MqttHelper mqttHelper;

    private boolean prevWarning = false;
    private boolean prevFire = false;
    private boolean prevManual = false;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannels();
        startForeground(SERVICE_NOTIFICATION_ID, createServiceNotification());

        mqttHelper = new MqttHelper(this);
        mqttHelper.connect();
    }

    @Override
    public void onConnectionChanged(boolean connected) {
        Log.d(TAG, "MQTT connected: " + connected);
    }

    @Override
    public void onMessageReceived(String topic, String message) {
        if (MqttHelper.EMERGENCY_TOPIC.equals(topic)) {
            handleEmergency(message);
        } else if (MqttHelper.SENSOR_TOPIC.equals(topic)) {
            processSensorData(message);
        }
    }

    private void handleEmergency(String message) {
        String reason = "unknown";
        try {
            reason = new JSONObject(message).optString("reason", "unknown");
        } catch (Exception ignored) { }

        showAlert(EMERGENCY_NOTIFICATION_ID,
                "EMERGENCY SERVICES NOTIFIED",
                "Emergency notification sent (" + reason + ").");
    }

    private void processSensorData(String message) {
        try {
            JSONObject d = new JSONObject(message);

            boolean smoke = d.optBoolean("smokeDetected", false);
            boolean flame = d.optBoolean("flame", false);
            boolean heat = d.optBoolean("tempHigh", false);
            boolean warning = d.optBoolean("warning", false);
            boolean fire = d.optBoolean("fire", false);
            boolean manual = d.optBoolean("manual", false);

            NotificationManager manager = getSystemService(NotificationManager.class);

            if (fire && !prevFire) {
                if (manager != null) manager.cancel(WARNING_NOTIFICATION_ID);
                showAlert(FIRE_NOTIFICATION_ID,
                        "FIRE CONFIRMED",
                        "Smoke, flame and high temperature detected! "
                                + "Open the app to cancel the auto-pump or emergency call.");
            } else if (warning && !prevWarning && !fire) {
                showAlert(WARNING_NOTIFICATION_ID,
                        "Fire alarm warning",
                        "Detected: " + triggeredList(smoke, flame, heat)
                                + ". You can start the pump from the app.");
            }

            if (manual && !prevManual) {
                showAlert(FIRE_NOTIFICATION_ID,
                        "MANUAL ALARM",
                        "The manual fire button was pressed.");
            }

            if (!warning && !fire && !manual && manager != null) {
                manager.cancel(WARNING_NOTIFICATION_ID);
                manager.cancel(FIRE_NOTIFICATION_ID);
            }

            prevWarning = warning;
            prevFire = fire;
            prevManual = manual;

        } catch (Exception e) {
            Log.e(TAG, "Sensor data error", e);
        }
    }

    private String triggeredList(boolean smoke, boolean flame, boolean heat) {
        ArrayList<String> items = new ArrayList<>();
        if (smoke) items.add("smoke");
        if (flame) items.add("flame");
        if (heat) items.add("high temperature");
        return String.join(" + ", items);
    }

    private void showAlert(int id, String title, String message) {
        Intent intent = new Intent(this, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);

        PendingIntent pendingIntent = PendingIntent.getActivity(
                this, id, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification notification = new NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setDefaults(Notification.DEFAULT_ALL)
                .setColor(Color.RED)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build();

        try {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.notify(id, notification);
        } catch (SecurityException e) {
            Log.e(TAG, "Notification permission missing", e);
        }
    }

    private Notification createServiceNotification() {
        Intent intent = new Intent(this, MainActivity.class);

        PendingIntent pendingIntent = PendingIntent.getActivity(
                this, 1, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new NotificationCompat.Builder(this, MONITOR_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Home Fire Alarm is monitoring")
                .setContentText("Background smoke, flame and heat monitoring is active.")
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setOngoing(true)
                .setContentIntent(pendingIntent)
                .build();
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager == null) return;

            NotificationChannel monitor = new NotificationChannel(
                    MONITOR_CHANNEL_ID,
                    "Fire alarm monitoring",
                    NotificationManager.IMPORTANCE_LOW);
            monitor.setDescription("Shows that background monitoring is running");

            NotificationChannel alerts = new NotificationChannel(
                    ALERT_CHANNEL_ID,
                    "Fire alarm alerts",
                    NotificationManager.IMPORTANCE_HIGH);
            alerts.setDescription("Warning, fire and emergency notifications");

            manager.createNotificationChannel(monitor);
            manager.createNotificationChannel(alerts);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (mqttHelper != null) mqttHelper.disconnect();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}