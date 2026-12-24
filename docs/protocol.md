# TouchSense BLE protocol (v2)

> **Older firmware only.** This describes `firmware/TouchSense`. The app now talks to the new
> glove over Wi-Fi instead: see [app-link.md](app-link.md).

Single source of truth for the link between the ESP32-S3 firmware
(`firmware/TouchSense/protocol.h`) and earlier versions of the Android app.
Change both together and bump `PROTOCOL_VERSION`.

BLE carries small, frequent data. Large data (thermal frames, alert snapshots)
goes over Wi-Fi: the ESP32 joins the phone's hotspot with credentials sent
here (`SET_WIFI`). The Wi-Fi transfer is defined in a later step.

All multi-byte integers are **little-endian**. Temperatures are **°C × 100** as `int16`.

## Advertising

- Name: `Touch Sensor-XXXX` (last two bytes of the BT MAC, hex)
- Advertised service UUID: the TouchSense service below (apps filter scans by it)

## GATT

Service `6e7a0001-5c3b-4d9e-8f2a-1b7c0d9e4a10`

| Characteristic | UUID | Properties |
|---|---|---|
| status  | `6e7a0002-5c3b-4d9e-8f2a-1b7c0d9e4a10` | read, notify |
| alert   | `6e7a0003-5c3b-4d9e-8f2a-1b7c0d9e4a10` | read, notify |
| control | `6e7a0004-5c3b-4d9e-8f2a-1b7c0d9e4a10` | write (with response) |
| info    | `6e7a0005-5c3b-4d9e-8f2a-1b7c0d9e4a10` | read |

The app requests MTU 247 after connecting (needed for `SET_WIFI`).

### status (21 bytes) — notified at 2 Hz and on change

| Offset | Type | Field | Notes |
|---|---|---|---|
| 0  | u8  | version | `2` |
| 1  | u8  | battery | 0–100 %, `0xFF` = unknown |
| 2  | u8  | flags | bit0 no battery · bit1 charging · bit2 sensor OK · bit3 time synced |
| 3  | u8  | wifiState | 0 not set up · 1 credentials saved · 2 connecting · 3 connected |
| 4  | u8  | dutyL | left motor PWM 0–255 |
| 5  | u8  | dutyR | right motor PWM 0–255 |
| 6  | i16 | peakL | hottest pixel, left half |
| 8  | i16 | peakR | hottest pixel, right half |
| 10 | i16 | trigger | vibration trigger = caution level |
| 12 | u8  | enabledBits | bit0 left motor · bit1 right motor |
| 13 | u16 | hotL | hot pixels, left half |
| 15 | u16 | hotR | hot pixels, right half |
| 17 | i16 | warning | warning level |
| 19 | i16 | critical | critical level |

### alert (20 bytes) — notified when an alert fires; read returns the last one

| Offset | Type | Field | Notes |
|---|---|---|---|
| 0  | u8  | version | `2` |
| 1  | u8  | severity | 0 caution · 1 warning · 2 critical |
| 2  | u8  | side | bit0 left · bit1 right (3 = both) |
| 3  | u8  | reserved | 0 |
| 4  | u32 | alertId | increases by one per alert since boot; key for the Wi-Fi snapshot |
| 8  | i16 | maxTemp | hottest pixel when the alert fired |
| 10 | u16 | reserved | 0 |
| 12 | u32 | epochSec | Unix time if the phone synced the clock, else 0 |
| 16 | u32 | uptimeMs | device uptime when the alert fired |

**Severity** uses three levels set from the app (saved on the device):
caution: peak > trigger (also starts the motors) · warning: peak ≥ warning ·
critical: peak ≥ critical. Defaults 50 / 70 / 90 °C. The device keeps
caution < warning < critical (≥ 1 °C apart; caution 25–150 °C, others ≤ 250 °C).

**Episode/dedupe:** per side, an alert fires when the severity rises above the
highest severity already reported in the current episode. An episode ends after
the side has been below the trigger for 5 s. Sides that rise in the same frame
are merged into one alert (`side = 3`).

### control — opcode byte + arguments

| Opcode | Name | Arguments |
|---|---|---|
| `0x01` | SET_TRIGGER | i16 trigger (°C×100), clamped to 25–150 °C, saved in flash |
| `0x02` | SET_MOTOR | u8 side (0 left, 1 right), u8 enabled (0/1), saved in flash |
| `0x03` | SET_WIFI | u8 ssidLen, ssid bytes, u8 passLen, pass bytes (UTF-8, ≤32 / ≤63) |
| `0x04` | SELF_TEST | – buzzes left, then right |
| `0x05` | TIME_SYNC | u32 Unix time (seconds) |
| `0x06` | CLEAR_WIFI | – forgets saved credentials |
| `0x07` | SET_LEVELS | i16 caution, i16 warning, i16 critical (°C×100), saved in flash |

Example: set trigger to 50.00 °C → `01 88 13`.

## Wi-Fi (HTTP on the phone's hotspot)

After `SET_WIFI` the device joins the hotspot (`wifiState` 2 → 3) and serves, on port 80:

| Request | Response |
|---|---|
| `GET /snapshot?id=N` | frame captured when alert `N` fired: 768 × int16 LE (°C×100), row-major 32×24; 404 if no longer kept (last 8 alerts) |
| `GET /frame` | latest live frame, same format |
| `GET /info` | short text info |

Alert ids restart at 1 when the device reboots, so the app only fetches
snapshots for alerts received during the current connection.

### info — UTF-8 text

`fw=1.0.0;proto=2;w=32;h=24;sensor=MLX90640;ip=<a.b.c.d>;ssid=<saved hotspot name>`

`ip` is the device's address on the hotspot (empty while not connected); it is
refreshed whenever the Wi-Fi state changes.

`ssid` is always last (so the name may contain `;`) and is empty when no hotspot
is saved. It changes after `SET_WIFI` / `CLEAR_WIFI`; the app re-reads it then.
The password is never exposed.
