# Touch Sense

A wearable that feels heat before you touch it. An ESP32-S3 with an MLX90640
thermal camera buzzes a left or right vibration motor when something hot is
nearby, and an Android app shows the device status and alert history.

The new glove uses two boards ([`firmware/sensor`](firmware/sensor) and
[`firmware/vision`](firmware/vision)). **The app connects to these over Wi-Fi and no longer
talks to the Bluetooth firmware in `firmware/TouchSense`.**

| Folder | What |
|---|---|
| [`firmware/sensor`](firmware/sensor), [`firmware/vision`](firmware/vision) | Firmware of the new glove (sensor board and camera board) |
| [`firmware/TouchSense`](firmware/TouchSense) | Older one-board ESP32-S3 sketch with Bluetooth (build notes, modules, nRF Connect testing) |
| [`app`](app) | Android app (Kotlin, Jetpack Compose, Material 3 with its own colors and shapes) |
| [`docs/app-link.md`](docs/app-link.md) | How the app connects to the glove, what it shows, and how it should look |
| [`tools/fake_glove`](tools/fake_glove) | Simulated glove for testing the app without hardware |
| [`tools/glove_model`](tools/glove_model) | Turns the CAD model of the glove into the line model in the app |
| [`docs/protocol.md`](docs/protocol.md) | Bluetooth protocol of the older firmware |

## Screenshots

| First start | Now | Now, while the glove warns |
|:---:|:---:|:---:|
| <img src="docs/screenshots/setup.png" width="220" alt="First start: the glove as a line drawing, and one button to connect it"> | <img src="docs/screenshots/home.png" width="220" alt="Now: the glove's picture with the object to grasp and its hot part marked, temperature and distance, three switches, a pile with the new alerts"> | <img src="docs/screenshots/home_warning.png" width="220" alt="Now while the glove warns: the card with the numbers has the color of the danger"> |
| **What the glove sees** | **Alerts** | **One alert** |
| <img src="docs/screenshots/picture.png" width="220" alt="The picture, large: white corners on the object the hand reaches for, its hot part tinted, and buttons for the thermal and distance views"> | <img src="docs/screenshots/alerts.png" width="220" alt="All alerts, with filters by kind"> | <img src="docs/screenshots/alert_detail.png" width="220" alt="One alert with its heat map"> |
| **Glove** | **One part** | **When to warn** |
| <img src="docs/screenshots/device.png" width="220" alt="Glove: a line model of the glove, its parts and the settings"> | <img src="docs/screenshots/device_part.png" width="220" alt="The thermal camera taken out of the glove, with its values around it"> | <img src="docs/screenshots/alert_levels.png" width="220" alt="The temperatures at which the glove warns, on one band"> |

All show the app on the simulated glove; the scenes in the glove's picture are computer-made. The app has a dark look, too.

## Quick start

1. Flash both boards: see the README in [`firmware/sensor`](firmware/sensor) and [`firmware/vision`](firmware/vision).
2. Build and run the app: `./gradlew :app:installDebug` (Android 16+).
3. In the app, tap **Connect** and choose the glove in Android's dialog.

No glove at hand? Run `python tools/fake_glove/fake_glove.py`, tap **Phone hotspot or the same Wi-Fi** in the emulator
and enter the address `10.0.2.2`.

## Wiring (older one-board version)

### Parts

| Part | Notes |
|---|---|
| ESP32-S3 dev board | Any ESP32-S3 board (e.g. ESP32-S3-DevKitC-1) |
| MLX90640 breakout | 55° or 110° FOV, **3.3 V** |
| 2 × coin / ERM vibration motors | 3 V, ~60–100 mA each |
| 2 × motor drivers | a "vibration motor module" **or** your own transistor switch (below) |
| Wires | keep I²C wires short (< 10–15 cm) |

### Pin summary

```mermaid
flowchart LR
    CAM["MLX90640 thermal camera<br/>(3.3 V only)"]
    ESP["<b>ESP32-S3</b><br/><br/>3V3 · GND<br/>GPIO 8 · SDA<br/>GPIO 9 · SCL<br/>GPIO 4 · motor L<br/>GPIO 5 · motor R<br/>GPIO 1 · battery"]
    DL["Motor driver (left)"]
    DR["Motor driver (right)"]
    ML(["Left motor"])
    MR(["Right motor"])
    BAT["LiPo + 100k / 100k divider<br/>(not fitted yet)"]

    CAM -- "VIN → 3V3, GND → GND" --- ESP
    CAM -- "SDA → GPIO 8" --- ESP
    CAM -- "SCL → GPIO 9" --- ESP
    ESP -- "GPIO 4 → IN" --> DL --> ML
    ESP -- "GPIO 5 → IN" --> DR --> MR
    BAT -. "midpoint → GPIO 1" .-> ESP
```

Every part also shares **GND** with the ESP32-S3. Never wire a motor straight to a GPIO: always go through a driver (see [Vibration motors](#2-vibration-motors)).

**Seeed XIAO ESP32S3 Sense** (the target board): build for `XIAO_ESP32S3` and the firmware
picks these pins automatically. The camera, microSD slot (D2, D8–D10) and user LED (GPIO 21)
are already wired on the board, so keep those free.

| Signal | XIAO pin | GPIO |
|---|---|---|
| MLX SDA | D4 | 5 |
| MLX SCL | D5 | 6 |
| Motor L (through a driver!) | D0 | 1 |
| Motor R (through a driver!) | D1 | 2 |
| Battery (later, 1:2 divider from BAT+) | D3 | 4 |

The XIAO's LED is single color: fast blink = waiting for the phone, slow blink = Bluetooth
connected but not on the hotspot, solid = both connected.

All pins can be changed in `firmware/TouchSense/config.h`.

### 1. MLX90640 thermal camera (I²C)

| MLX90640 | ESP32-S3 |
|---|---|
| VIN | 3V3 |
| GND | GND |
| SDA | GPIO 8 |
| SCL | GPIO 9 |

- Power it from **3V3**, not 5 V.
- The bus runs at 1 MHz for 16 frames/s. Long or loose wires cause read errors. If you
  get them, shorten the wires or set `SENSOR_RATE` to `MLX90640_8_HZ`.
- Mount the camera facing forward. The left half of the image drives the left motor.
  If the sides come out swapped, flip `MIRROR_VIEW` in `firmware/TouchSense/config.h`.

### 2. Vibration motors

> ⚠️ **Never connect a bare motor directly to a GPIO pin.** A motor draws 60–100 mA, but a GPIO
> pin can only supply a few tens of mA. A motor also sends a voltage spike back into the pin
> when it switches off.

**Option A: vibration motor module (easiest).** The module already has the transistor and diode.

```
Module VCC -> 3V3 (or 5V)
Module GND -> GND
Module IN  -> GPIO 4 (left)  /  GPIO 5 (right)
```

**Option B: your own transistor switch (one per motor).**

```
 3V3 (or 5V) ──────┬───────────┐
                   │           │
                 Motor     Diode 1N4148 / 1N5819
                   │      (cathode/stripe to + supply)
                   ├───────────┘
                   │
                 Drain / Collector
 GPIO 4/5 ──[1kΩ]── Gate / Base   (N-MOSFET e.g. AO3400, or NPN e.g. 2N2222 / S8050)
                 Source / Emitter
                   │
 GND ──────────────┘
```

- Use a logic-level N-MOSFET (one that switches fully on at 3.3 V), or an NPN transistor with a 1 kΩ base resistor.
- The flyback diode goes **across the motor**, with the stripe toward the + supply.
- The ESP32 GND and the motor supply GND must be connected.
- Mount the motors on the matching sides of the wearer (left motor on the left).

### 3. Battery (not fitted yet)

The app shows "No battery" for now. To add one later:

```
 LiPo + ──[100kΩ]──┬──[100kΩ]── GND
                   │
                GPIO 1   (reads half the battery voltage)
```

Then set `BATTERY_PRESENT 1` in `firmware/TouchSense/config.h`. Power the board itself through a LiPo
charger/regulator board, never straight from the cell into 3V3.

### 4. Check the wiring

1. Upload `firmware/TouchSense/TouchSense.ino` and open the Serial Monitor at **115200** baud.
2. At power-up the **left** motor buzzes, then 1 s later the **right** one does
   (`Motor test: left` / `Motor test: right`). If a motor stays silent, check its driver,
   the shared GND and the diode direction. If the order is wrong, swap the motor pins.
3. You should see `MLX90640 ready`. If you see `MLX90640 not found!` instead, check
   SDA/SCL, 3V3 and the wire length. BLE keeps running anyway, so the app still connects.
4. Hold something warm (a cup of hot water, aimed at the open surface) in front of one
   half of the camera. That side's motor should vibrate, and the app should get an alert.
