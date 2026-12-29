# Home Fire and Smoke Detection System

An ESP32 fire alarm simulated in Wokwi, with an Android companion app connected over MQTT.

## Structure
- `Embedded-System/`: ESP32 sketch, Wokwi circuit and library list
- `Android-App/`: Android app (Java)
- `Screenshots/`: project screenshots

## Run the simulation
Open https://wokwi.com/projects/483751584562518017, or copy the three files in `Embedded-System/` into a new ESP32 project on Wokwi.

In the simulation, the slide switch stands in for the flame sensor and the blue LED for the pump.

## Run the app
Open `Android-App/` in Android Studio, let Gradle sync, then run it.

## Note
The demo uses the public broker `broker.hivemq.com` without authentication, so anyone who knows the topic names can read the data or send commands. Use it for demonstration only.
