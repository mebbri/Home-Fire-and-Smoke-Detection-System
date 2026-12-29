package com.example.homefirealarm;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

public class MqttHelper {

    private static final String TAG = "MqttHelper";
    private static final String BROKER_URL = "tcp://broker.hivemq.com:1883";

    public static final String SENSOR_TOPIC    = "homefirealarm/group7/sensors";
    public static final String EMERGENCY_TOPIC = "homefirealarm/group7/emergency";
    public static final String COMMAND_TOPIC   = "homefirealarm/group7/pump/command";

    // Commands understood by the ESP32 sketch
    public static final String CMD_PUMP_ON     = "ON";
    public static final String CMD_PUMP_OFF    = "OFF";
    public static final String CMD_STOP_PUMP   = "STOP_PUMP";
    public static final String CMD_CANCEL_PUMP = "CANCEL";
    public static final String CMD_CANCEL_CALL = "CANCEL_CALL";
    public static final String CMD_CANCEL_BOTH = "CANCEL_BOTH";
    public static final String CMD_CALL_NOW    = "CALL";

    private MqttClient mqttClient;
    private final MqttListener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public interface MqttListener {
        void onConnectionChanged(boolean connected);
        void onMessageReceived(String topic, String message);
    }

    public MqttHelper(MqttListener listener) {
        this.listener = listener;
    }

    private void notifyConnection(boolean connected) {
        mainHandler.post(() -> {
            if (listener != null) listener.onConnectionChanged(connected);
        });
    }

    private void notifyMessage(String topic, String message) {
        mainHandler.post(() -> {
            if (listener != null) listener.onMessageReceived(topic, message);
        });
    }

    public void connect() {
        new Thread(() -> {
            try {
                if (mqttClient != null && mqttClient.isConnected()) return;

                mqttClient = new MqttClient(
                        BROKER_URL,
                        "HomeFireAlarm-" + UUID.randomUUID(),
                        new MemoryPersistence()
                );

                mqttClient.setCallback(new MqttCallbackExtended() {
                    @Override
                    public void connectComplete(boolean reconnect, String serverURI) {
                        if (reconnect) {
                            // clean session: subscriptions are lost, so subscribe again
                            notifyConnection(true);
                            new Thread(() -> subscribeTopics()).start();
                        }
                    }

                    @Override
                    public void connectionLost(Throwable cause) {
                        Log.e(TAG, "Connection lost", cause);
                        notifyConnection(false);
                    }

                    @Override
                    public void messageArrived(String topic, MqttMessage message) {
                        String received = new String(message.getPayload(), StandardCharsets.UTF_8);
                        Log.d(TAG, topic + " -> " + received);
                        notifyMessage(topic, received);
                    }

                    @Override
                    public void deliveryComplete(IMqttDeliveryToken token) { }
                });

                MqttConnectOptions options = new MqttConnectOptions();
                options.setCleanSession(true);
                options.setConnectionTimeout(10);
                options.setKeepAliveInterval(30);
                options.setAutomaticReconnect(true);

                mqttClient.connect(options);
                subscribeTopics();
                notifyConnection(true);

            } catch (Exception e) {
                Log.e(TAG, "MQTT connection failed", e);
                notifyConnection(false);
            }
        }).start();
    }

    private void subscribeTopics() {
        try {
            mqttClient.subscribe(
                    new String[]{SENSOR_TOPIC, EMERGENCY_TOPIC},
                    new int[]{1, 1}
            );
        } catch (Exception e) {
            Log.e(TAG, "Subscribe failed", e);
        }
    }

    public boolean isConnected() {
        return mqttClient != null && mqttClient.isConnected();
    }

    public void publishCommand(String command) {
        new Thread(() -> {
            try {
                if (mqttClient == null || !mqttClient.isConnected()) {
                    notifyConnection(false);
                    return;
                }
                MqttMessage message = new MqttMessage(command.getBytes(StandardCharsets.UTF_8));
                message.setQos(1);
                message.setRetained(false);
                mqttClient.publish(COMMAND_TOPIC, message);
                Log.d(TAG, "Command sent: " + command);
            } catch (Exception e) {
                Log.e(TAG, "Command failed", e);
            }
        }).start();
    }

    public void disconnect() {
        new Thread(() -> {
            try {
                if (mqttClient != null && mqttClient.isConnected()) {
                    mqttClient.disconnect();
                }
                notifyConnection(false);
            } catch (Exception e) {
                Log.e(TAG, "Disconnect failed", e);
            }
        }).start();
    }
}