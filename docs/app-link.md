# How the app connects to the glove

The message format is defined in [`protocol/PROTOCOL.md`](../protocol/PROTOCOL.md) (version 1).
This page only covers what the app does with it. The code is in `app/src/main/java/edu/saihs/touchsense`, folders `link`, `vision`, `fusion` and `scene`.

## Two ways to connect

| | Glove's hotspot (normal) | Phone's hotspot (backup) |
|---|---|---|
| Who joins whom | The app joins `TouchSense-XXXX` | The glove joins the phone's hotspot, or the same Wi-Fi |
| Address | `192.168.4.1` | `touchsense.local`, or the IP address typed in the app |
| Glove setting | `mode ap` (default) | `ssid`, `pw`, then `mode sta` (serial port of the camera board) |
| Android dialog | Every time | None |

For the glove's hotspot the app uses `WifiNetworkSpecifier`. The request leaves out internet access and only
this app's sockets use that network, so the phone's default network stays on mobile data.

Android shows its confirmation dialog on every connection. It skips the dialog only when the request also names
the hotspot's hardware address (BSSID), and the glove does not send that address today.

## What the screens show

Three pages: **Now** (picture, numbers, the three functions, newest alerts), **Alerts** and **Glove** (state of every
part, settings). The content follows what the glove can really do; how it looks is under [Look](#look).

| Screen | Source |
|---|---|
| Top line of Now and Glove: link, signal, battery | `0x41` HEARTBEAT and STATUS. More under [Signal](#signal) |
| Now: Temperature, Grasp assist, Sharp objects | `0x23` MODE_SET, three independent switches. Temperature covers hot and cold. After a restart the glove has everything on |
| The glove's picture on Now and in large | The camera's picture with what the three functions found marked on it (below) |
| "Paused" on the Sharp objects switch | The app's own recognition (below), and `ERR_VISION_STALE` in STATUS when results reach the glove too late. It shows once the recognition has been out of order for 3 seconds more than it worked, so a weak link does not make it flicker. "No picture" goes as soon as there is one. While somebody tests the glove with a computer (`LC_TEST`), all three switches say "Paused" |
| Hottest and coldest spot, sensor view | `0x03` thermal image, 4 a second. The app repeats the firmware's rule (`readTemp`): the single hottest and coldest pixel are skipped, and so is every pixel without a reading. The side of a spot is measured from the middle of the hand, like that of the nearest object and with its distance; without one, as if it were 30 cm away |
| Nearest object and its side, distance grid | `0x02` distance image, up to 15 a second, only while a page shows them or something is very hot. The app repeats the firmware's filter (`NavFilter` with `dropTable`: no table, side measured from the middle of the hand) because the glove does not send the result: change both together. After a second without images it says "Waiting for a reading", never that nothing is near |
| Alert levels | Parameters `TEMP_HOT_WARN`, `TEMP_HOT_STRONG` and `TEMP_COLD`, stored on the glove (defaults 50, 60 and 5 °C) |
| Critical level | Only in the app (default 90): the glove has two heat levels. It decides the color, the alert history and the notification |
| Vibration: four motors, strength, buzzer | Parameters `MOTOR_ENABLE_MASK`, `MOTOR_MAX_DUTY`, `BUZZER_ENABLE`. The glove refuses to switch the last motor off. The strength (25-100 %) is a step between the voltage at which every motor surely starts and its rated one, so the weakest can still be felt; the motor tests use the chosen one, on a glove with older firmware always the strongest. More under [The four motors](#the-four-motors) |
| Grasp assist: near distance | Parameter `DIST_ALERT`. The pulses are fastest from here on |
| What the motors do now, as a hand with a dot for each motor | `pattern_id` in STATUS. `model/Feel.kt` holds the rhythms of `firmware/sensor/src/core/vocab.cpp`: change both together |
| Glove: the model with its parts | `0x01` STATUS (thermal camera, distance sensor, fuel gauge, display) and `0x41` HEARTBEAT (camera, pictures a second). More under [The glove as a model](#the-glove-as-a-model) |
| Test motors one by one, test one motor, hardware check | `0x26` TEST_RUN and `0x08` TEST_RESULT. The glove writes the result texts, in Chinese |
| Alerts and notifications | `0x05` EVENT. Hot and cold objects are saved with the next thermal image and the side of its hottest or coldest spot, sharp ones with their kind and distance; the time is the phone's. Sharp objects and warning and critical heat send a notification; the newest 20 stay. The same kind of sharp object counts again after 10 quiet seconds |
| Alerts on Now | A pile with one card for each new alert, at most 5; the number beside it is exact. An alert is new until it was in an opened pile or on the Alerts page. A tap opens the pile. From there, and only from there, swiping up opens the Alerts page |

The images are requested with `0x25` STREAM_CTRL: the thermal ones after connecting, because the alert history needs
them, too, the distances only while a page shows them, or while the glove warns that something is very hot: the entry
for the critical level needs its side.

- No data for 2 s closes the connection. The app tries again every second.
- MODE_SET is sent up to 3 times, a parameter up to 5 times, until the glove confirms it.
- Another protocol version: the app says so and sends nothing.
- When the sensor board stops answering, its last values disappear instead of staying on screen.
- Two seconds after the battery falls below 20 % the glove switches its camera and its Wi-Fi off. What it does after
  that the app cannot know.
- While somebody tests the glove with a computer it does not warn, and the app says so.

## Signal

The glove measures once a second how well it hears the phone and sends that in HEARTBEAT (`p[3]`, dBm). The app
smooths it over a few seconds (`link/Signal.kt`).

| Bars | dBm | |
|---|---|---|
| 4 | from -55 | |
| 3 | from -66 | |
| 2 | below that | |
| 1, orange | below -75, until it is back at -71 | A notice says that the picture may stall |

-75 comes from this glove: at -78 dBm the picture already stopped for seconds, at -39 dBm never. When the link breaks,
the app says whether the signal was weak just before, or the battery below 20 %, where the glove switches its Wi-Fi off.
**Glove > Connection** draws the last two minutes and counts the breaks of the last ten.

## The glove as a model

A tap on a part, or on its name below, turns the glove, opens it and brings that part close; its values stand around
it. A second tap, the cross or the back gesture puts everything together again. A broken part is red in the whole
glove, too.

- The model is the light version of the glove (`V2_輕量版`). It has the same four motors as the glove in use now, but no
  display.
- `tools/glove_model/build_model.py` turns the CAD assembly into `res/raw/glove.bin` (47,756 triangles, 0.9 MB in the
  APK). Run it again when the case changes; its first lines say how.
- `ui/glove/GlovePainter.kt` draws it with OpenGL ES 3.0, without a library: faces in the color of the card, edges and
  outlines as lines with round ends. A thread of its own draws, and only when something changes: at rest it draws
  nothing. When the graphics chip cannot do it, a flat drawing takes its place.
- **Glove > Developer > Hardware check** plays the check on the model (`GloveCheck.kt`): the glove comes apart, each part
  lights up while it is tested, goes back and gets a check mark. The picture may lag behind the results, never run ahead
  of them. A broken part stays outside, red and with a cross. Only when the glove itself reports that nothing is wrong
  does it turn round once, faster and faster, and say "Check complete". The motors get no mark, because only a hand can
  tell whether they run. The display is not on the model, so it shows in the list below only.
- **Glove > Vibration** shows the glove as its wearer sees it (`MotorSwitches.kt`). The motors shine through the case and
  are the switches.
- Around a motor that runs there are waves (`MotorWaves.kt`), on both pages and on the motors of the big model. The app
  works out which one runs from `pattern_id`; during a test the glove names it in TEST_RESULT.
- Measured on the emulator only: 60 pictures a second while it moves.

## The four motors

Left is ERM4, front ERM5, right ERM6, and back, towards the wrist, ERM2; together they are the mask `0x3A`. ERM1 and
ERM3 do not exist any more. Older firmware may still report them (`0x3F`): the app drops their bits as it reads
`MOTOR_ENABLE_MASK`, so all it shows and sends is about these four. When ERM2 is switched off, ERM4 and ERM6 play its
prompts together. The sensor board does the same (`firmware/sensor/src/core/glove.cpp`): change both together.

Until such a glove is updated, it plays the prompts for left and right on the two missing motors, although the app shows
all four switched on: low battery and warmth at one side are not felt. Switching any motor off and on again under
**Glove > Vibration** repairs that, too. Warnings of danger use all motors and are felt either way.

## Look

So that new pages fit in (`ui/theme`, `ui/components`):

- **Corners tell what something is.** 28 dp: the one card of a page that matters most. 16 dp: lists, notes, settings.
  8 dp: labels on a picture. Round from end to end: only what a finger presses, and the bar at the bottom.
- **Color means danger.** Otherwise there is only the ground, ink and one teal, which marks what can be pressed or is on.
  The five danger colors are in `ExtendedColors.kt`. The main card is filled with one only while the glove warns. The
  colors are the app's own and do not follow the wallpaper: a wallpaper could make them look like a danger.
- **One pen.** Logo, signs, hand and glove are lines with round ends. New signs go into `Signs.kt`; there is no icon library.
- **The logo shows the link.** Connected: its eye is open, teal, and blinks now and then. Searching: it looks left and
  right. No link: it is closed. The words at the other end of the line say the same (`LogoMark.kt`).
- **A shadow means that something lies on top**: the bar at the bottom and the pile of alerts, nothing else.
- **Say it once.** What works normally needs no words, except the link: "Connected" is always there. The bar at the
  bottom has signs only, because each page says its name at its top. A state never depends on color alone.
- Texts exist in English and Traditional Chinese. Large text, a narrow phone and a phone on its side have to work.
- The font is Roboto Flex under the SIL Open Font License 1.1; copyright and license are inside the font file.

Different from the Bluetooth version:

- The setup page offers two ways to connect instead of a list of nearby devices.
- Temperature and Sharp objects are no longer a choice between two modes. The glove runs its functions side by side.
- The clock tile and the motor power chart are gone: the glove reports neither.
- The app cannot send the phone's hotspot name to the glove. That is set on the glove's serial port.

## Recognizing sharp objects

While the switch is on, the app opens a second connection (WebSocket 82) for the video, about 10 pictures a second.

1. The newest picture is made 416 pixels wide; pictures that arrive in the meantime are dropped.
2. The model (`app/src/main/assets/sharp.onnx`, ONNX Runtime, on the phone's processor) looks at it turned in four
   directions, because a hand turns and the model only knows things the right way up. When the first two directions
   take more than 150 ms, the other two wait for the next picture.
3. The app sends one `0x20` VISION_RESULT per picture, also when nothing was found. **The glove decides**: it warns when
   2 of the last 3 results show something sharp and an object is within the near distance.

A picture that is too dark or covered gets no result, so the glove lets the wearer feel that recognition does not work.
The pictures are not saved and do not leave the phone. Recognition goes on while the phone's screen is off. Ten minutes
after the link is lost the app lets the phone sleep; from then on it may find the glove again only when the phone wakes up.

The model is the one trained in `tools/pc_vision`. `train/export_app.py` writes the two files in `assets` and checks
that the exported model gives the same values as the original. On the 25 pictures from the glove's camera it finds the
sharp object in 11 of 14 at the warning limit (0.5) and warns for none of the 11 harmless ones. That is too few to rely
on, and it has not been tried on real knives.

Not tested yet: speed and battery use on a real phone, and the whole chain with the real glove.

## The glove's picture

Now shows the camera's picture on one card with the temperature and the distance; a tap opens it large. Everything the
three functions found is marked on this one picture (package `scene`, no Android classes):

| Function | Mark |
|---|---|
| Grasp assist | A white frame around **one** thing, the one the hand is reaching for, with its name. Only the corners while it is farther away than the near distance, a closed frame from there on |
| Temperature | No frame: the hot or cold part itself is tinted and outlined in the color of its alert level, with its temperature. The outlines are smoothed to the size of a thermal pixel (4 % of the picture's width), and places closer together than that count as one |
| Sharp objects | A purple frame with the name |
| A dangerous temperature beyond the edge of the picture | A label with an arrow at that edge: the thermal camera sees more than the camera |

Color always means danger, and white never does. What belongs to the same object goes on one label, for example "Cup 72°".

**Which thing is it?** The distance image is cut into connected surfaces, without the table and walls behind them.
The nearest one within 80 cm is marked. When the model recognizes something at that place, its box gives the frame its
exact edges and its name; a thing with a name comes before a slightly nearer one without, but not before one that is
much nearer. Something the model does not know still gets a frame, called "Object". Without distances the recognized
thing nearest the middle is marked, without a number. Another thing has to win twice in a row before the frame moves, a thing missing in
one picture only keeps its frame, and a name fades over a few pictures, so nothing jumps.

**One model.** Everyday things and sharp objects come from the same run of the same model, so grasp assistance does not
need a second one. While Sharp objects is on, the model runs for every picture anyway, because the glove needs the
result. With only Grasp assist on, it runs once a second while Now is on screen, every 0.4 s in the large page's view
with marks, and not at all otherwise. Now shows at most two pictures a second.

The names are a hint, not a fact: about one in four is wrong. Names the model never got right in the tests are not shown, and below a confidence of 0.5 the label says "Object".
How the model was trained and measured is in `tools/pc_vision/README.md`.

**How the three sensors come together.** They sit up to 4 cm apart, so near objects appear at different places in their
images. The distance of each pixel puts the temperature where the camera sees the object. When the distance
sensor stops, its last image is dropped and the temperature is placed as if everything were 50 cm away. It is a port of
`tools/pc_vision/fusion`; the steps and their limits are in `ALGORITHM.md` there.

1. The processor pairs the newest distance and thermal image with each camera picture and works out an 80x60 depth
   and temperature map (package `fusion`, no Android classes).
2. Joint bilateral upsampling brings both maps to the edges in the picture. For the marks the processor does it at
   320x240 (`HeatMap`); for the large page's other three views the graphics chip does it for every pixel (OpenGL ES 3.0,
   `ui/glove/FusionRenderer.kt`). `FusionShade` is that shader in Kotlin for the unit tests: change both together.

The glove serves one video connection, so the pictures come from the one the sharp-object recognition uses. While a
screen shows them that connection stays open also when the Sharp objects switch is off. The large page has a switch
that takes the picture off Now.

The sensor positions come from `assets/fusion_calib.json`. The camera's lens in it is measured, the positions of the
other two sensors are design values. A calibration made with the PC tools comes first once it is on the phone:

    adb push fusion_calib.json /sdcard/Android/data/edu.saihs.touchsense/files/

The app reads it when it starts. The glove's own warnings do not depend on any of this.

Not tested yet: a real glove with this page, a fully measured calibration, and speed, heat and battery use on a real phone.

## Testing

- Unit tests: `./gradlew :app:testDebugUnitTest` (message format, retries, reconnecting, alert history, recognition without the model).
- Without a glove: `python tools/fake_glove/fake_glove.py`, then enter `10.0.2.2` in the emulator.
  The release build is for phones only (arm64). For the emulator of a PC (x86_64) add an option: `./gradlew :app:installRelease -Pemulator`.
  Type `hot 72`, `cold 2`, `dist 230`, `img C:/photo.jpg`, `err 0x10`, `rssi -80` or `drop` to change what the glove does.
- The marks and the fusion: `scene <dataset folder>` replays camera, distance and thermal data that belong together.
  `python -m fusion.synth` in `tools/pc_vision` writes such datasets. The unit tests in `fusion` compare the app with
  the PC version; `python -m fusion.export_golden` writes their data.
