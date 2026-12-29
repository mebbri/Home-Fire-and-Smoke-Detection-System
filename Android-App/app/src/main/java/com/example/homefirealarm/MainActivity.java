package com.example.homefirealarm;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends AppCompatActivity
        implements MqttHelper.MqttListener {

    private static final int NOTIFICATION_PERMISSION = 100;

    private TextView tvConnection, tvAlarm, tvSmoke, tvFlame, tvTemp;
    private TextView tvPump, tvPumpCountdown, tvCallCountdown, tvEmergency, tvHistory;
    private Button btnPumpOn, btnPumpOff, btnCancelPump, btnCancelCall, btnCancelBoth, btnCallNow;

    private MqttHelper mqttHelper;
    private SharedPreferences preferences;
    private final ArrayList<String> history = new ArrayList<>();

    // Latest state from the ESP32
    private boolean warning, fire, manual, pump, pumpCancelled, callCancelled, callSent;
    private int pumpCountdown, callCountdown;

    // Previous state, used to log only changes
    private boolean firstMessage = true;
    private boolean prevWarning, prevFire, prevManual, prevPump, prevPumpCancelled, prevCallCancelled;

    // Map link of the last emergency notification
    private String lastMapLink = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        initializeViews();

        preferences = getSharedPreferences("FireAlarmHistory", MODE_PRIVATE);
        loadHistory();

        requestNotificationPermission();
        startMonitoringService();

        mqttHelper = new MqttHelper(this);
        mqttHelper.connect();

        setupButtons();
        updateButtons();
    }

    private void initializeViews() {
        tvConnection = findViewById(R.id.tvConnection);
        tvAlarm = findViewById(R.id.tvAlarm);
        tvSmoke = findViewById(R.id.tvSmoke);
        tvFlame = findViewById(R.id.tvFlame);
        tvTemp = findViewById(R.id.tvTemp);
        tvPump = findViewById(R.id.tvPump);
        tvPumpCountdown = findViewById(R.id.tvPumpCountdown);
        tvCallCountdown = findViewById(R.id.tvCallCountdown);
        tvEmergency = findViewById(R.id.tvEmergency);
        tvHistory = findViewById(R.id.tvHistory);

        btnPumpOn = findViewById(R.id.btnPumpOn);
        btnPumpOff = findViewById(R.id.btnPumpOff);
        btnCancelPump = findViewById(R.id.btnCancelPump);
        btnCancelCall = findViewById(R.id.btnCancelCall);
        btnCancelBoth = findViewById(R.id.btnCancelBoth);
        btnCallNow = findViewById(R.id.btnCallNow);
    }

    // ---------- What is allowed right now ----------

    private boolean canStartPump()  { return warning || fire || manual; }
    private boolean canCancelPump() { return fire && !pump && !pumpCancelled; }
    private boolean canCancelCall() { return (fire || manual) && !callSent && !callCancelled; }

    private boolean isConnected() {
        return mqttHelper != null && mqttHelper.isConnected();
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    private void send(String command, String doneMessage) {
        if (!isConnected()) {
            toast("MQTT is disconnected");
            return;
        }
        mqttHelper.publishCommand(command);
        toast(doneMessage);
    }

    // ---------- Buttons ----------

    private void setupButtons() {

        btnPumpOn.setOnClickListener(v -> {
            if (!isConnected()) { toast("MQTT is disconnected"); return; }
            if (pump) { toast("Pump is already running"); return; }
            if (!canStartPump()) { toast("Pump is locked: no sensor is triggered"); return; }
            send(MqttHelper.CMD_PUMP_ON, "Start pump command sent");
        });

        btnPumpOff.setOnClickListener(v -> {
            if (!isConnected()) { toast("MQTT is disconnected"); return; }
            if (!pump) { toast("Pump is not running"); return; }
            send(MqttHelper.CMD_STOP_PUMP, "Stop pump command sent");
        });

        btnCancelPump.setOnClickListener(v -> {
            if (!isConnected()) { toast("MQTT is disconnected"); return; }
            if (!fire) { toast("Nothing to cancel: fire is not confirmed"); return; }
            if (pump) { toast("Pump already running. Use STOP PUMP"); return; }
            if (pumpCancelled) { toast("Auto-pump is already cancelled"); return; }
            send(MqttHelper.CMD_CANCEL_PUMP, "Auto-pump cancel sent");
        });

        btnCancelCall.setOnClickListener(v -> {
            if (!isConnected()) { toast("MQTT is disconnected"); return; }
            if (!(fire || manual)) { toast("Nothing to cancel: no confirmed fire"); return; }
            if (callSent) { toast("Emergency services were already notified"); return; }
            if (callCancelled) { toast("Emergency notification is already cancelled"); return; }
            send(MqttHelper.CMD_CANCEL_CALL, "Emergency call cancel sent");
        });

        btnCancelBoth.setOnClickListener(v -> {
            if (!isConnected()) { toast("MQTT is disconnected"); return; }
            if (!(fire || manual)) { toast("Nothing to cancel: no confirmed fire"); return; }
            if (!canCancelPump() && !canCancelCall()) { toast("Nothing left to cancel"); return; }
            send(MqttHelper.CMD_CANCEL_BOTH, "False alarm: cancelling both");
        });

        btnCallNow.setOnClickListener(v -> {
            if (!isConnected()) { toast("MQTT is disconnected"); return; }
            new AlertDialog.Builder(this)
                    .setTitle("Notify emergency services?")
                    .setMessage("This sends an emergency notification with your home location immediately.")
                    .setPositiveButton("NOTIFY", (d, w) ->
                            send(MqttHelper.CMD_CALL_NOW, "Emergency notification requested"))
                    .setNegativeButton("Cancel", null)
                    .show();
        });

        // Tap the emergency box to open the home location on the map
        tvEmergency.setOnClickListener(v -> {
            if (lastMapLink != null && !lastMapLink.isEmpty()) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(lastMapLink)));
                } catch (Exception e) {
                    toast("No app found to open the map");
                }
            }
        });
    }

    // Buttons stay tappable; dimmed means "not applicable right now"
    private void styleButton(Button button, boolean active) {
        button.setEnabled(true);
        button.setAlpha(active ? 1f : 0.35f);
    }

    private void updateButtons() {
        boolean connected = isConnected();

        styleButton(btnPumpOn, connected && canStartPump() && !pump);
        styleButton(btnPumpOff, connected && pump);
        styleButton(btnCancelPump, connected && canCancelPump());
        styleButton(btnCancelCall, connected && canCancelCall());
        styleButton(btnCancelBoth, connected && (canCancelPump() || canCancelCall()));
        styleButton(btnCallNow, connected);
    }

    // ---------- Permissions and service ----------

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                    this,
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    NOTIFICATION_PERMISSION
            );
        }
    }

    private void startMonitoringService() {
        Intent intent = new Intent(this, FireAlarmService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(this, intent);
        } else {
            startService(intent);
        }
    }

    // ---------- MQTT callbacks ----------

    @Override
    public void onConnectionChanged(boolean connected) {
        tvConnection.setText(connected ? "CONNECTED" : "DISCONNECTED");
        tvConnection.setTextColor(Color.parseColor(connected ? "#4CAF50" : "#F44336"));
        updateButtons();
    }

    @Override
    public void onMessageReceived(String topic, String message) {
        if (MqttHelper.EMERGENCY_TOPIC.equals(topic)) {
            handleEmergencyMessage(message);
        } else if (MqttHelper.SENSOR_TOPIC.equals(topic)) {
            processSensorData(message);
        }
    }

    // ---------- Emergency notification with location ----------

    private void handleEmergencyMessage(String message) {
        String reason = "unknown";
        String trigger = "unknown";
        String address = "";
        String map = "";
        double lat = 0;
        double lng = 0;

        try {
            JSONObject json = new JSONObject(message);
            reason = json.optString("reason", "unknown");
            trigger = json.optString("trigger", "unknown");
            address = json.optString("address", "");
            map = json.optString("map", "");
            lat = json.optDouble("lat", 0);
            lng = json.optDouble("lng", 0);
        } catch (Exception ignored) { }

        boolean hasCoords = !(lat == 0 && lng == 0);
        lastMapLink = hasCoords ? map : "";

        String time = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());

        StringBuilder text = new StringBuilder();
        text.append("EMERGENCY SERVICES NOTIFIED at ").append(time)
                .append("\n(").append(trigger).append(": ").append(reason).append(")");

        if (!address.isEmpty()) {
            text.append("\nAddress sent: ").append(address);
        }
        if (hasCoords) {
            text.append(String.format(Locale.US, "\nGPS sent: %.6f, %.6f", lat, lng));
            text.append("\nTap to open the map");
        } else {
            text.append("\nGPS coordinates are not set in the sketch");
        }

        tvEmergency.setText(text.toString());
        tvEmergency.setTextColor(Color.parseColor("#FF5252"));

        String historyLocation = !address.isEmpty() ? address
                : (hasCoords ? String.format(Locale.US, "%.6f, %.6f", lat, lng) : "no location");
        addHistory("EMERGENCY SERVICES NOTIFIED (" + trigger + ": " + reason + ") - " + historyLocation);
    }

    // ---------- Sensor data ----------

    private void processSensorData(String message) {
        try {
            JSONObject json = new JSONObject(message);

            int smokeValue = json.optInt("smoke", 0);
            boolean smokeDetected = json.optBoolean("smokeDetected", false);
            boolean flame = json.optBoolean("flame", false);
            double temperature = json.optDouble("temperature", 0);
            boolean tempHigh = json.optBoolean("tempHigh", false);

            warning = json.optBoolean("warning", false);
            fire = json.optBoolean("fire", false);
            manual = json.optBoolean("manual", false);
            pump = json.optBoolean("pump", false);
            pumpCountdown = json.optInt("pumpCountdown", 0);
            pumpCancelled = json.optBoolean("pumpCancelled", false);
            callCountdown = json.optInt("callCountdown", 0);
            callCancelled = json.optBoolean("callCancelled", false);
            callSent = json.optBoolean("callSent", false);

            logChanges(smokeDetected, flame, tempHigh);

            updateSensorViews(smokeValue, smokeDetected, flame, temperature, tempHigh);
            updateStatusViews(smokeDetected, flame, tempHigh);
            updateButtons();

        } catch (Exception e) {
            Toast.makeText(this, "Invalid sensor message", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------- History ----------

    private void logChanges(boolean smoke, boolean flame, boolean heat) {
        if (!firstMessage) {
            if (fire && !prevFire) {
                addHistory("FIRE CONFIRMED (smoke + flame + heat)");
            } else if (warning && !prevWarning) {
                addHistory("WARNING: " + triggeredList(smoke, flame, heat));
            }
            if (!warning && prevWarning) addHistory("Sensors back to normal");

            if (manual && !prevManual) addHistory("Manual button override ON");
            if (!manual && prevManual) addHistory("Manual button override OFF");

            if (pump && !prevPump) addHistory("Pump started");
            if (!pump && prevPump) addHistory("Pump stopped");

            if (pumpCancelled && !prevPumpCancelled) addHistory("Auto-pump cancelled");
            if (callCancelled && !prevCallCancelled) addHistory("Emergency notification cancelled");
        }

        firstMessage = false;
        prevWarning = warning;
        prevFire = fire;
        prevManual = manual;
        prevPump = pump;
        prevPumpCancelled = pumpCancelled;
        prevCallCancelled = callCancelled;
    }

    private String triggeredList(boolean smoke, boolean flame, boolean heat) {
        ArrayList<String> items = new ArrayList<>();
        if (smoke) items.add("smoke");
        if (flame) items.add("flame");
        if (heat) items.add("high temperature");
        return String.join(" + ", items);
    }

    private void addHistory(String event) {
        String time = new SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())
                .format(new Date());

        history.add(0, event + " - " + time);
        while (history.size() > 50) history.remove(history.size() - 1);

        preferences.edit()
                .putString("history_json", new JSONArray(history).toString())
                .apply();

        renderHistory();
    }

    private void loadHistory() {
        history.clear();
        try {
            JSONArray array = new JSONArray(preferences.getString("history_json", "[]"));
            for (int i = 0; i < array.length(); i++) history.add(array.getString(i));
        } catch (Exception ignored) { }
        renderHistory();
    }

    private void renderHistory() {
        if (history.isEmpty()) {
            tvHistory.setText("No alarm history yet.");
            return;
        }
        tvHistory.setText(String.join("\n\n", history));
    }

    // ---------- UI updates ----------

    private void updateSensorViews(int smokeValue, boolean smokeDetected,
                                   boolean flame, double temperature, boolean tempHigh) {

        tvSmoke.setText(smokeDetected
                ? "Smoke: DETECTED (" + smokeValue + ")"
                : "Smoke: Normal (" + smokeValue + ")");
        tvSmoke.setTextColor(Color.parseColor(smokeDetected ? "#D32F2F" : "#000000"));

        tvFlame.setText(flame ? "Flame: DETECTED" : "Flame: None");
        tvFlame.setTextColor(Color.parseColor(flame ? "#D32F2F" : "#000000"));

        tvTemp.setText(String.format(Locale.US, "Temperature: %.1f °C%s",
                temperature, tempHigh ? " (HIGH)" : ""));
        tvTemp.setTextColor(Color.parseColor(tempHigh ? "#D32F2F" : "#000000"));
    }

    private void updateStatusViews(boolean smoke, boolean flame, boolean heat) {

        // Main banner
        if (fire) {
            tvAlarm.setText("FIRE CONFIRMED");
            tvAlarm.setBackgroundColor(Color.parseColor("#B71C1C"));
        } else if (manual) {
            tvAlarm.setText("MANUAL ALARM ACTIVE");
            tvAlarm.setBackgroundColor(Color.parseColor("#B71C1C"));
        } else if (warning) {
            int count = (smoke ? 1 : 0) + (flame ? 1 : 0) + (heat ? 1 : 0);
            tvAlarm.setText("WARNING - " + count + " of 3 sensors triggered");
            tvAlarm.setBackgroundColor(Color.parseColor("#F57C00"));
        } else {
            tvAlarm.setText("AREA SAFE");
            tvAlarm.setBackgroundColor(Color.parseColor("#244B36"));
        }

        // Pump
        tvPump.setText(pump ? "PUMP ON" : "PUMP OFF");
        tvPump.setBackgroundColor(Color.parseColor(pump ? "#81D4FA" : "#FFFFFF"));

        if (pump) {
            tvPumpCountdown.setText("Pump running (ESP32 stops it after 60 s)");
        } else if (pumpCountdown > 0) {
            tvPumpCountdown.setText("Auto-pump starts in " + pumpCountdown + " s");
        } else if (fire && pumpCancelled) {
            tvPumpCountdown.setText("Auto-pump cancelled");
        } else if (fire) {
            tvPumpCountdown.setText("Auto-pump starting...");
        } else {
            tvPumpCountdown.setText("Auto-pump: standby");
        }

        // Emergency notification
        if (callSent) {
            tvCallCountdown.setText("Emergency notification sent");
        } else if (callCountdown > 0) {
            tvCallCountdown.setText("Emergency notification in " + callCountdown + " s");
        } else if ((fire || manual) && callCancelled) {
            tvCallCountdown.setText("Emergency notification cancelled");
        } else {
            tvCallCountdown.setText("Emergency notification: standby");
        }

        if (!warning && !fire && !manual) {
            tvEmergency.setText("Emergency services: not notified");
            tvEmergency.setTextColor(Color.WHITE);
            lastMapLink = "";
        }
    }

    @Override
    protected void onDestroy() {
        if (mqttHelper != null) mqttHelper.disconnect();
        super.onDestroy();
    }
}