#include <WiFi.h>
#include <PubSubClient.h>
#include <DHT.h>

// WiFi settings
const char* ssid = "Wokwi-GUEST";
const char* password = "";

// MQTT settings
const char* mqtt_server = "broker.hivemq.com";
const char* SENSOR_TOPIC       = "homefirealarm/group7/sensors";
const char* PUMP_COMMAND_TOPIC = "homefirealarm/group7/pump/command";
const char* EMERGENCY_TOPIC    = "homefirealarm/group7/emergency";

// ESP32 pins
#define MQ2_PIN      34
#define FLAME_PIN    27
#define BUTTON_PIN   14
#define DHT_PIN      4
#define BUZZER_PIN   25
#define RED_LED_PIN  26
#define PUMP_PIN     18

// Thresholds
#define SMOKE_THRESHOLD 3700
#define TEMP_THRESHOLD  50.0
// Home location sent with every emergency notification (replace with yours)
const char* HOME_ADDRESS = "House No. 123, Kebele 02, near [landmark], Debre Markos, Amhara, Ethiopia";
const char* HOME_LAT     = "10.340000";
const char* HOME_LNG     = "37.720000";
// Timing
// Demo values
// For final demo: PUMP_GRACE 90000, CALL_GRACE 120000,
// CALL_COOLDOWN 300000
const unsigned long PUMP_DURATION = 60000;
const unsigned long PUMP_GRACE    = 10000;
const unsigned long CALL_GRACE    = 10000;
const unsigned long CALL_COOLDOWN = 30000;

DHT dht(DHT_PIN, DHT22);
WiFiClient espClient;
PubSubClient client(espClient);

bool smokeDetected = false;
bool flameDetected = false;
bool tempHigh = false;
bool fireConfirmed = false;
bool warningActive = false;
bool manualActive = false;
bool pumpActive = false;

// Pump countdown
bool pumpCountdownActive = false;
bool pumpCancelled = false;
unsigned long pumpCountdownStart = 0;

// Emergency notification countdown
bool callCountdownActive = false;
bool callCancelled = false;
bool callSent = false;
bool everCalled = false;
unsigned long callCountdownStart = 0;
unsigned long lastCallTime = 0;

float temperature = 25.0;
int smokeValue = 0;

// Button debounce
bool lastBtnReading = HIGH;
bool btnState = HIGH;
unsigned long lastDebounce = 0;

unsigned long lastPublish = 0;
unsigned long lastDhtRead = 0;
unsigned long lastBlink = 0;
unsigned long pumpStartTime = 0;

bool blinkState = false;

// Publish immediately when any important state changes
bool publishNow = false;
uint16_t lastStateBits = 0xFFFF;


// ---------- PUMP ----------

void stopPump() {
  pumpActive = false;
  digitalWrite(PUMP_PIN, LOW);
  Serial.println("PUMP OFF");
}

void startPump() {
  if (!warningActive && !fireConfirmed && !manualActive) {
    Serial.println("Pump blocked: no sensor trigger and no manual override");
    return;
  }

  pumpActive = true;
  pumpCountdownActive = false;
  pumpStartTime = millis();

  digitalWrite(PUMP_PIN, HIGH);
  Serial.println("PUMP ON");
}


// ---------- EMERGENCY NOTIFICATION ----------

void requestEmergencyCall(const char* reason, const char* source) {

  if (everCalled && millis() - lastCallTime < CALL_COOLDOWN && String(source) != "manual") {
    Serial.println("Emergency notification blocked: cooldown active");
    return;
  }

  String mapLink = String("https://maps.google.com/?q=") + HOME_LAT + "," + HOME_LNG;

  Serial.println("==================================");
  Serial.println("  EMERGENCY SERVICES NOTIFIED!");
  Serial.print("  Trigger : ");
  Serial.println(source);
  Serial.print("  Reason  : ");
  Serial.println(reason);
  Serial.print("  Address : ");
  Serial.println(HOME_ADDRESS);
  Serial.print("  GPS     : ");
  Serial.print(HOME_LAT);
  Serial.print(", ");
  Serial.println(HOME_LNG);
  Serial.print("  Map     : ");
  Serial.println(mapLink);
  Serial.printf("  Temp: %.1f C | Smoke: %d | Flame: %d\n",
                temperature, smokeValue, flameDetected);
  Serial.println("==================================");

  String msg = "{\"call\":true";
  msg += ",\"trigger\":\"" + String(source) + "\"";
  msg += ",\"reason\":\"" + String(reason) + "\"";
  msg += ",\"address\":\"" + String(HOME_ADDRESS) + "\"";
  msg += ",\"lat\":" + String(HOME_LAT);
  msg += ",\"lng\":" + String(HOME_LNG);
  msg += ",\"map\":\"" + mapLink + "\"";
  msg += ",\"temperature\":" + String(temperature, 1);
  msg += ",\"smoke\":" + String(smokeValue);
  msg += "}";

  if (client.connected()) {
    client.publish(EMERGENCY_TOPIC, msg.c_str());
  }

  callSent = true;
  callCountdownActive = false;
  everCalled = true;
  lastCallTime = millis();
}

// ---------- COUNTDOWNS ----------

void handlePumpCountdown() {

  if (!fireConfirmed) {
    pumpCountdownActive = false;
    pumpCancelled = false;
    return;
  }

  if (pumpCancelled || pumpActive) return;

  if (!pumpCountdownActive) {
    pumpCountdownActive = true;
    pumpCountdownStart = millis();

    Serial.println("Fire confirmed: pump countdown started");
    return;
  }

  if (millis() - pumpCountdownStart >= PUMP_GRACE) {
    pumpCountdownActive = false;
    startPump();
  }
}


void handleCallCountdown() {

  bool trigger = fireConfirmed || manualActive;

  if (!trigger) {
    callCountdownActive = false;
    callCancelled = false;
    callSent = false;
    return;
  }

  if (callCancelled || callSent) return;

  if (!callCountdownActive) {
    callCountdownActive = true;
    callCountdownStart = millis();

    Serial.println("Fire confirmed: emergency notification countdown started");
    return;
  }

  if (millis() - callCountdownStart >= CALL_GRACE) {
    requestEmergencyCall(manualActive ? "manual button pressed" : "fire confirmed", "automatic");
  }
}


// ---------- MQTT CALLBACK ----------

void mqttCallback(char* topic, byte* payload, unsigned int length) {

  String command = "";

  for (unsigned int i = 0; i < length; i++) {
    command += (char)payload[i];
  }

  command.trim();

  Serial.print("MQTT command: ");
  Serial.println(command);

  if (String(topic) == PUMP_COMMAND_TOPIC) {

    if (command == "ON") {
      startPump();
    }

    else if (command == "OFF") {
      stopPump();
      // User stopped the pump on purpose: do not auto-restart it
      pumpCancelled = true;
      pumpCountdownActive = false;
    }

    else if (command == "CANCEL") {
      pumpCancelled = true;
      pumpCountdownActive = false;

      Serial.println("Auto-pump CANCELLED by user");
    }

    else if (command == "CANCEL_CALL") {
      callCancelled = true;
      callCountdownActive = false;

      Serial.println("Emergency notification CANCELLED by user");
    }

    // Cancel both countdowns
    else if (command == "CANCEL_BOTH") {

      pumpCancelled = true;
      pumpCountdownActive = false;

      callCancelled = true;
      callCountdownActive = false;

      Serial.println("==================================");
      Serial.println("FALSE ALARM CONFIRMED BY USER");
      Serial.println("Automatic pump CANCELLED");
      Serial.println("Emergency notification CANCELLED");
      Serial.println("==================================");
    }

    else if (command == "STOP_PUMP") {
      stopPump();
      manualActive = false;
      // User stopped the pump on purpose: do not auto-restart it
      pumpCancelled = true;
      pumpCountdownActive = false;

      Serial.println("PUMP STOPPED BY USER");
    }

   else if (command == "CALL") {
  requestEmergencyCall("requested from app", "manual");
}

    // Let the app see the result right away
    publishNow = true;
  }
}


// ---------- WIFI ----------

void connectWiFi() {

  Serial.print("Connecting to WiFi");

  WiFi.begin(ssid, password);

  while (WiFi.status() != WL_CONNECTED) {
    delay(500);
    Serial.print(".");
  }

  Serial.println("\nWiFi connected!");
}


// ---------- MQTT CONNECTION ----------

void reconnectMQTT() {

  while (!client.connected()) {

    Serial.println("Connecting to MQTT...");

    String clientId = "ESP32-HomeFireAlarm-" +
                      String((uint32_t)ESP.getEfuseMac(), HEX);

    if (client.connect(clientId.c_str())) {

      Serial.println("MQTT connected!");

      client.subscribe(PUMP_COMMAND_TOPIC);

      publishNow = true;

    } else {

      Serial.print("MQTT failed: ");
      Serial.println(client.state());

      delay(3000);
    }
  }
}


// ---------- BUTTON ----------

void handleButton() {

  bool reading = digitalRead(BUTTON_PIN);

  if (reading != lastBtnReading) {
    lastDebounce = millis();
  }

  if (millis() - lastDebounce > 50 && reading != btnState) {

    btnState = reading;

    if (btnState == LOW) {

      manualActive = !manualActive;

      if (manualActive) {

        Serial.println("MANUAL OVERRIDE: ON");

        // Immediate pump activation
        startPump();

      } else {

        Serial.println("MANUAL OVERRIDE: OFF");

        if (!fireConfirmed && !warningActive) {
          stopPump();
        }
      }
    }
  }

  lastBtnReading = reading;
}


// ---------- SENSORS ----------

void readSensors() {

  smokeValue = analogRead(MQ2_PIN);

  flameDetected = (digitalRead(FLAME_PIN) == LOW);

  if (millis() - lastDhtRead >= 2000) {

    lastDhtRead = millis();

    float t = dht.readTemperature();

    if (!isnan(t)) {
      temperature = t;
    }
  }

  smokeDetected = (smokeValue >= SMOKE_THRESHOLD);
  tempHigh = (temperature >= TEMP_THRESHOLD);

  // All three sensors must confirm fire
  fireConfirmed = smokeDetected && flameDetected && tempHigh;

  warningActive = smokeDetected || flameDetected || tempHigh;

  // Handle automatic countdowns
  handlePumpCountdown();
  handleCallCountdown();

  // Alarm indication
  if (fireConfirmed || manualActive) {

    digitalWrite(RED_LED_PIN, HIGH);
    tone(BUZZER_PIN, 1000);

  }

  else if (warningActive) {

    if (millis() - lastBlink >= 500) {

      lastBlink = millis();
      blinkState = !blinkState;

      digitalWrite(RED_LED_PIN, blinkState);

      if (blinkState) {
        tone(BUZZER_PIN, 600);
      } else {
        noTone(BUZZER_PIN);
      }
    }
  }

  else {

    digitalWrite(RED_LED_PIN, LOW);
    noTone(BUZZER_PIN);
  }

  // Stop pump if no warning and no manual override
  if (!warningActive && !manualActive && pumpActive) {
    stopPump();
  }

  Serial.printf(
    "Smoke:%d | Flame:%d | Temp:%.1f | Warn:%d | Fire:%d | Manual:%d\n",
    smokeValue,
    flameDetected,
    temperature,
    warningActive,
    fireConfirmed,
    manualActive
  );
}


// ---------- STATE CHANGE DETECTION ----------

void checkStateChange() {

  uint16_t bits = 0;

  bits |= (smokeDetected       ? 1 : 0) << 0;
  bits |= (flameDetected       ? 1 : 0) << 1;
  bits |= (tempHigh            ? 1 : 0) << 2;
  bits |= (fireConfirmed       ? 1 : 0) << 3;
  bits |= (warningActive       ? 1 : 0) << 4;
  bits |= (manualActive        ? 1 : 0) << 5;
  bits |= (pumpActive          ? 1 : 0) << 6;
  bits |= (pumpCancelled       ? 1 : 0) << 7;
  bits |= (callCancelled       ? 1 : 0) << 8;
  bits |= (callSent            ? 1 : 0) << 9;
  bits |= (pumpCountdownActive ? 1 : 0) << 10;
  bits |= (callCountdownActive ? 1 : 0) << 11;

  if (bits != lastStateBits) {
    lastStateBits = bits;
    publishNow = true;
  }
}


// ---------- PUBLISH SENSOR DATA ----------

void publishSensorData() {

  // Round UP so the last second shows 1 instead of 0
  long pumpLeft = 0;
  if (pumpCountdownActive) {
    unsigned long elapsed = millis() - pumpCountdownStart;
    pumpLeft = (elapsed >= PUMP_GRACE) ? 0 : (PUMP_GRACE - elapsed + 999) / 1000;
  }

  long callLeft = 0;
  if (callCountdownActive) {
    unsigned long elapsed = millis() - callCountdownStart;
    callLeft = (elapsed >= CALL_GRACE) ? 0 : (CALL_GRACE - elapsed + 999) / 1000;
  }

  String payload = "{";

  payload += "\"smoke\":" + String(smokeValue);
  payload += ",\"temperature\":" + String(temperature, 1);
  payload += ",\"flame\":" + String(flameDetected ? "true" : "false");
  payload += ",\"smokeDetected\":" + String(smokeDetected ? "true" : "false");
  payload += ",\"tempHigh\":" + String(tempHigh ? "true" : "false");
  payload += ",\"warning\":" + String(warningActive ? "true" : "false");
  payload += ",\"fire\":" + String(fireConfirmed ? "true" : "false");
  payload += ",\"manual\":" + String(manualActive ? "true" : "false");
  payload += ",\"pump\":" + String(pumpActive ? "true" : "false");
  payload += ",\"pumpCountdown\":" + String(pumpLeft);
  payload += ",\"pumpCancelled\":" + String(pumpCancelled ? "true" : "false");
  payload += ",\"callCountdown\":" + String(callLeft);
  payload += ",\"callCancelled\":" + String(callCancelled ? "true" : "false");
  payload += ",\"callSent\":" + String(callSent ? "true" : "false");

  payload += "}";

  if (client.connected()) {
    bool ok = client.publish(SENSOR_TOPIC, payload.c_str());
    if (!ok) {
      Serial.println("PUBLISH FAILED (payload too big?)");
    }
  }

  Serial.println(payload);
}


// ---------- SETUP ----------

void setup() {

  Serial.begin(115200);

  pinMode(MQ2_PIN, INPUT);
  pinMode(FLAME_PIN, INPUT_PULLUP);
  pinMode(BUTTON_PIN, INPUT_PULLUP);

  pinMode(BUZZER_PIN, OUTPUT);
  pinMode(RED_LED_PIN, OUTPUT);
  pinMode(PUMP_PIN, OUTPUT);

  digitalWrite(BUZZER_PIN, LOW);
  digitalWrite(RED_LED_PIN, LOW);
  digitalWrite(PUMP_PIN, LOW);

  dht.begin();

  connectWiFi();

  client.setServer(mqtt_server, 1883);
  client.setBufferSize(512);   // default 256 bytes is too small for the JSON
  client.setCallback(mqttCallback);

  Serial.println("Home Fire Alarm Started!");
}


// ---------- MAIN LOOP ----------

void loop() {

  if (!client.connected()) {
    reconnectMQTT();
  }

  client.loop();

  handleButton();

  readSensors();

  // Pump safety limit
  if (pumpActive && millis() - pumpStartTime >= PUMP_DURATION) {

    stopPump();
    manualActive = false;
  }

  checkStateChange();

  // Publish every 1 s during a countdown, otherwise every 2 s,
  // and immediately when any state changes
  unsigned long publishInterval =
      (pumpCountdownActive || callCountdownActive) ? 1000 : 2000;

  if (publishNow || millis() - lastPublish >= publishInterval) {

    publishNow = false;
    lastPublish = millis();

    publishSensorData();
  }

  delay(100);
}