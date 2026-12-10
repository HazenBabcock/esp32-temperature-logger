# esp32-temperature-logger

<img src="android/climate_logger_screenshot.png" alt="A device's screen in Climate Logger: the latest reading and 7 days of temperature, humidity and pressure charts" width="300" align="right">

Logs temperature, relative humidity and air pressure from a Bosch BME280 on an
Adafruit Feather ESP32-S3, and sends the readings out two ways at once:

- **Over USB:** the ESP32 prints a reading every minute on its USB serial port, and a
  Python logger on the host writes them to one CSV file per day.
- **Over WiFi:** every hour the ESP32 joins WiFi, sets its clock by NTP and publishes
  its readings to an [ntfy](https://ntfy.sh) topic. Each message repeats recent
  readings, and readings that failed to send are kept and sent later, so a receiver
  can fill gaps on its own. [docs/protocol.md](docs/protocol.md) has the details.

The device's settings (WiFi network, ntfy topic, name, reading interval) are changed
with text commands, over USB from a computer or over Bluetooth LE from a computer or
the phone app. Bluetooth works only while the device's setup window is open: always
on a new device, otherwise after holding its Boot button for 2 seconds.

Climate Logger, an Android app in `android/`, sets devices up over Bluetooth, follows
any number of devices' ntfy topics, keeps their readings, and charts them.

## Hardware

- Adafruit Feather ESP32-S3, 4 MB flash / 2 MB PSRAM (Adafruit 5477, USB ID `239a:811b`).
- BME280 breakout (Adafruit 2652) on the STEMMA QT port, I2C address 0x77.
- A 3D-printed case. [cad/](cad/README.md) has the FreeCAD files, STLs to print and
  the bill of materials.

## Firmware

The firmware is in `firmware/`, built with PlatformIO. Versions are pinned in
`platformio.ini`.

```bash
cd firmware
pio run -t upload
```

Once this firmware is on the board, `pio run -t upload` resets the board into its
bootloader, flashes it and restarts it without any button presses. The Arduino core's
USB serial port reboots into the bootloader on a 1200 baud touch or on esptool's
reset sequence. Settings, stored readings and Bluetooth bonds are kept in flash
across uploads.

`tinyuf2-partitions-4MB-one-app.csv` replaces the board's two 1408 KB app slots, which
are only needed for over-the-air updates, with one 2816 KB slot. WiFi, TLS and
Bluetooth together come to about 1.4 MB.

The first flash, onto Adafruit's factory test sketch, needs the buttons because that
sketch ignores the reset request. Hold **Boot**, press and release **Rst**, release
**Boot**. The board then appears as `303a:1001 Espressif USB JTAG/serial debug unit`.
In that mode PlatformIO's 1200 baud touch can reset the chip straight back into the
old sketch, so flash with esptool directly. Run this from `firmware/` after
`pio run`, with `framework` set to `~/.platformio/packages/framework-arduinoespressif32`:

```bash
esptool --chip esp32s3 --port /dev/ttyACM0 --before no-reset --after watchdog-reset write-flash -z --flash-mode dio --flash-freq 80m --flash-size 4MB 0x0 $framework/variants/adafruit_feather_esp32s3/bootloader-tinyuf2.bin 0x8000 .pio/build/feather_esp32s3/partitions.bin 0xe000 $framework/tools/partitions/boot_app0.bin 0x10000 .pio/build/feather_esp32s3/firmware.bin
```

`--after watchdog-reset` matters. The default RTS reset leaves the chip in the
bootloader after a button-entered flash, and pressing **Rst** works too.

The sensor runs in forced mode with 1x oversampling and the IIR filter off. This is
Bosch's suggested setting for weather monitoring: one conversion per reading, then the
sensor sleeps, so self-heating is negligible. WiFi is on only for the few seconds of
each hourly publish. The pressure is the raw pressure where the sensor sits, not
corrected to sea level.

### Serial output

One JSON object per line for each minute's reading, and `#`-prefixed status lines:

```
# esp32-temperature-logger firmware 2026.11.19.2, device 00005e005342 (esp32-5342)
# BME280 found at 0x77
{"uptime_ms": 1503, "temperature_c": 21.43, "relative_humidity_percent": 45.20, "pressure_hpa": 1009.81}
# publish 2026-11-20T01:00:04Z sent 1 new reading in 1 message
```

`uptime_ms` is the time since boot, so a drop in uptime means the board reset. If the
sensor stops responding, the firmware prints a status line and retries every 5 s.

## Remote logging over ntfy

Set the device up over USB with `esp32-temperature-logger-configure`, which is
installed with the host logger below. Stop the logger first, because both need the
serial port to themselves.

```bash
esp32-temperature-logger-configure wifi
esp32-temperature-logger-configure new-topic
esp32-temperature-logger-configure show
```

- `wifi` asks for the network name and then the password, at a hidden prompt, so the
  password never lands in shell history. The ESP32 only sees 2.4 GHz networks.
- `new-topic` gives the device a long random topic (`esp32tl-` and 24 hex digits)
  and prints its link. Keep topics random: on ntfy.sh anyone who knows a topic can
  read it and post to it. If the device already has a topic, `new-topic` refuses
  unless given `--replace`, because phones following the old topic stop getting
  readings. Move a phone over afterwards with the app's "Device settings
  (Bluetooth)" and "Follow it as it is", which keeps its readings.
- `show` lists the settings and the topic's link, `https://ntfy.sh/<topic>`, to
  subscribe from the ntfy app, a browser or a script. The WiFi password and access
  token show only as set or not set: the device never sends them back.
- `set` and `clear` change settings, `set ntfy_topic <topic>` sets a topic you
  choose, `token` sets an access token for a self-hosted server, `status` shows the
  clock and the last publish, and `publish-now` takes an extra reading and publishes
  at once.

The settings are described in [docs/protocol.md](docs/protocol.md). The default
server is `https://ntfy.sh`. Messages are posted at ntfy's lowest priority, so
subscribing in the ntfy app doesn't buzz the phone every hour.

### Setup over Bluetooth

The same commands work over Bluetooth LE with `esp32-temperature-logger-ble`, which
takes the same subcommands plus `scan`. Install it with
`pip install -e '.[bluetooth]'`.

The device accepts Bluetooth connections only while its setup window is open:

- always, while WiFi isn't set up, so a new device needs no button press;
- otherwise hold the **Boot** button for 2 seconds. The window stays open while a
  client is connected and closes 5 minutes after the last connection ends.

The NeoPixel pulses blue while the window is open.

```bash
esp32-temperature-logger-ble scan
esp32-temperature-logger-ble wifi-scan
esp32-temperature-logger-ble --device esp32-5342 wifi
```

The links are encrypted, using "Just Works" pairing with bonding. On a Linux laptop,
pair once by hand: BlueZ refuses pairing while no pairing agent is registered,
because the adapter then isn't bondable. With the window open, run `bluetoothctl`
and enter:

```
agent NoInputNoOutput
default-agent
pair <device address from scan>
quit
```

After that the bond is remembered and the tool connects without pairing again.
Android phones show their own pairing dialog instead; see the app below.

## Android app: Climate Logger

Kotlin and Jetpack Compose, Android 12 (API 31) and newer. Build and install a debug
build on a phone connected over adb:

```bash
cd android
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./gradlew installDebug
```

- **Setting a device up over Bluetooth:** Add device, then Find devices. A new device
  shows up by itself; for one that's already set up, hold its Boot button for 2
  seconds first. The device screen's menu has the same thing as "Device settings
  (Bluetooth)". The first connection shows Android's pairing dialog; tap Pair and
  leave contact sharing off. The app then shows the device's status and a form:
  - Name, WiFi network and password. "Choose from the networks it sees" lists what
    the device's own scan finds; hidden networks aren't listed, so type their name.
    The password goes to the device over the encrypted link and isn't kept on the
    phone; leave it blank to keep the saved one. Passwords and access tokens show as
    you type; the eye button hides them. The keyboard stays in password mode, so it
    doesn't learn them.
  - Advanced: server, topic, access token, reading interval and repeats. A new device
    gets a random `esp32tl-` topic.
  - **Save and test** sends only the settings that changed, checking them against the
    device's rules first, then has the device take a reading and publish it, and
    follows the device. Each step shows its result, including the device's reason if
    the publish fails, such as a wrong WiFi password, so you can fix it and try again
    while still connected.
  - A device the phone follows under another topic is moved to the new topic, with
    its readings kept. **Follow it as it is** follows an already-publishing device
    without changing anything.
  - The connection stays up through a rotation or a short trip to another app, and
    closes after 3 minutes in the background so the device's setup window can close.
- **Following a topic:** enter a device's ntfy topic, or paste the whole topic link,
  plus an access token if the server needs one. The app fetches once to check before
  adding it. Only `https://` servers are supported.
- **Fetching:** the app fetches every device's new messages when it opens, on pull to
  refresh, and every 3 hours in the background (WorkManager, only with a network).
  Readings are kept in an SQLite database on the phone, one row per device and time,
  so repeated readings are ignored. With 24 repeats per message and ntfy.sh keeping
  messages for about 12 hours, no gap opens as long as the phone fetches at least
  every 36 hours.
- **Untrusted messages:** anyone who knows a topic can post to it, so the app accepts
  only what the firmware could send (the rules are in
  [docs/protocol.md](docs/protocol.md)). A reading timed in the future or outside the
  sensor's range is skipped, and one fetch reads at most about 4 MB, leaving the rest
  for the next. Forged messages can't crash the app or claim future readings, but
  someone with the topic can still post believable readings, so keep topics private.
- **Device screen:** temperature, humidity and pressure as three charts on one time
  axis, with 24 hour, 7 day, 30 day and full ranges. Touch or drag to read the values
  at a moment; the readings are also available as a table. Lines break where readings
  are missing.
- **Warnings:** the list flags a device that has missed two readings, and any fetch
  problem.
- **CSV export:** each device's readings can be exported through the share sheet,
  with local timestamps and the temperature in both °C and °F.
- **Topic link:** "Share topic link" in a device's menu sends its
  `https://ntfy.sh/<topic>` link through the share sheet, which can also copy it, and
  tapping the link at the bottom of the device screen copies it. Use it to follow the
  device from another phone or a computer. An access token, if the server needs
  one, isn't included.
- **Units:** temperatures show in °F by default; switch to °C from the list's menu.
- **Storage:** the phone keeps every reading until you remove the device, about
  0.33 MB per device per year at one reading an hour. Removing a device deletes its
  readings from the phone; the device keeps publishing.

Release builds are signed only if the four `climateLoggerRelease*` properties are in
`~/.gradle/gradle.properties`; see `android/app/build.gradle.kts`.

## Host logger

From the repository's root folder:

```bash
python3 -m venv .venv
.venv/bin/pip install -e '.[test]'
.venv/bin/esp32-temperature-logger
```

By default the logger opens the port matching
`/dev/serial/by-id/usb-Adafruit_Feather_ESP32-S3_*` and writes to
`~/esp32-logger`. See `--help` for the options, such as `--output-dir`. Opening the port needs
membership of the `dialout` group. If the board is unplugged or resets, the logger
records the disconnect and reopens the port when it comes back.

Output, one folder per local date:

```
~/esp32-logger/2026-11-19/readings.csv
~/esp32-logger/2026-11-19/status.log
```

`readings.csv` columns:

| column | meaning |
| --- | --- |
| `timestamp` | host time when the line arrived, ISO 8601 with UTC offset |
| `uptime_ms` | board uptime when it took the reading |
| `temperature_c` | °C |
| `relative_humidity_percent` | % RH |
| `pressure_hpa` | station pressure, hPa |

`status.log` collects the firmware's status lines, connects and disconnects, lines that
could not be parsed, and a warning if the port goes quiet for 3 minutes.

## Tests

The host logger and configure tool:

```bash
.venv/bin/pytest
```

The firmware's plain C++ parts, compiled for the laptop: settings validation, the
reading store, the message builder, command line assembly, the setup window's timing
and the WiFi scan list:

```bash
cd firmware
pio test -e native
```

The Android app's message parsing, ntfy handling, chart scaling, display formatting,
CSV export, and the Bluetooth setup protocol (command pieces, reply assembly, reply
parsing and the settings checks), on the JVM:

```bash
cd android
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./gradlew testDebugUnitTest
```

## License

MIT, see [LICENSE](LICENSE). The Adafruit board models in `cad/adafruit.FCStd` are
Adafruit's, under their own MIT license in `cad/LICENSE-adafruit.txt`. McMaster-Carr's
screw and nut models aren't included; [cad/README.md](cad/README.md) explains how to add
them.
