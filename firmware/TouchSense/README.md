# TouchSense firmware (ESP32-S3)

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

See [Wiring in the main README](../../README.md#wiring). In short: MLX90640 on SDA 8 / SCL 9 (3V3),
left motor driver on GPIO 4, right on GPIO 5. Never connect a bare motor directly to a GPIO pin.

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
