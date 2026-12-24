# TouchSense firmware (ESP32-S3)

> Older one-board version with Bluetooth. The app now talks to the two-board glove over Wi-Fi
> ([`firmware/sensor`](../sensor), [`firmware/vision`](../vision)) and no longer connects to this sketch.

Thermal-haptics wearable: an MLX90640 (32×24) looks ahead; each half of the
view drives one vibration motor when something is hotter than the trigger
temperature (stronger = closer). The Android app connects over **BLE** for
status, alerts and settings. Large data (frames, alert snapshots) will travel
over **Wi-Fi** — the ESP32 joins the phone's hotspot with credentials the app
sends over BLE (stubbed for now).

Ported from `esp32s3_mlx90640_web`; the web dashboard is replaced by BLE.

## Build

- Board: **ESP32-S3** with Arduino-ESP32 core **3.x** (tested 3.3.12). The bundled
  `BLE` library runs on NimBLE on the S3.
- Library: **Adafruit MLX90640** (+ Adafruit BusIO).
- Target board: **Seeed XIAO ESP32S3 Sense** (`config.h` switches pins and LED for it).
  In the Arduino IDE pick *XIAO_ESP32S3* with *PSRAM: OPI PSRAM*, or:
  ```sh
  arduino-cli compile --fqbn esp32:esp32:XIAO_ESP32S3:PSRAM=opi firmware/TouchSense
  ```
- The ESP32-S3-DevKitC-1 still works:
  ```sh
  arduino-cli compile --fqbn esp32:esp32:esp32s3:CDCOnBoot=cdc firmware/TouchSense
  ```
- No camera yet? Set `SIMULATE_SENSOR 1` in `config.h` (or pass
  `--build-property "compiler.cpp.extra_flags=-DSIMULATE_SENSOR=1"`) for a
  drifting fake hot spot.

## Wiring

Sensors and motors of this one-board version.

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

All pins can be changed in `config.h`.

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
  If the sides come out swapped, flip `MIRROR_VIEW` in `config.h`.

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

Then set `BATTERY_PRESENT 1` in `config.h`. Power the board itself through a LiPo
charger/regulator board, never straight from the cell into 3V3.

### 4. Check the wiring

1. Upload `TouchSense.ino` and open the Serial Monitor at **115200** baud.
2. At power-up the **left** motor buzzes, then 1 s later the **right** one does
   (`Motor test: left` / `Motor test: right`). If a motor stays silent, check its driver,
   the shared GND and the diode direction. If the order is wrong, swap the motor pins.
3. You should see `MLX90640 ready`. If you see `MLX90640 not found!` instead, check
   SDA/SCL, 3V3 and the wire length. BLE keeps running anyway, so the app still connects.
4. Hold something warm (a cup of hot water, aimed at the open surface) in front of one
   half of the camera. That side's motor should vibrate, and the app should get an alert.

## Modules

| File | Role |
|---|---|
| `config.h` | pins, thresholds, timings |
| `protocol.h` | BLE packet structs, UUIDs, opcodes (mirrors `docs/protocol.md`) |
| `thermal.*` | sensor task on core 0, shared frame + stats, simulator |
| `haptics.*` | LEDC motors, closeness → duty, hysteresis, self-test, fail-safe |
| `alerts.*` | caution/warning/critical episodes, snapshot ring buffer, phone clock |
| `ble_service.*` | GATT server: status / alert / control / info |
| `settings.*` | NVS: trigger, motor enables, Wi-Fi credentials |
| `wifi_link.*` | stub: stores hotspot credentials, reports state |
| `battery.*` | placeholder until battery hardware exists |

## Testing with nRF Connect

1. Serial (115200): `Motor test: left/right`, `BLE advertising as Touch Sensor-XXXX`.
2. Connect, enable notifications on `…0002` (status, 2 Hz) and `…0003` (alert).
3. Write `01 88 13` to `…0004` → trigger 50.00 °C (survives reboot).
4. Write `04` → motor self-test.
5. Warm object in front of one half → alert notification with that side.

The full byte layout is in [`docs/protocol.md`](../../docs/protocol.md).
