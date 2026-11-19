# esp32-temperature-logger

Logs temperature, relative humidity and air pressure from a Bosch BME280 on an
Adafruit Feather ESP32-S3. The ESP32 takes one reading a minute and prints it on its
USB serial port; a Python logger on the host timestamps each reading and writes it to
one CSV file per day.

## Hardware

- Adafruit Feather ESP32-S3, 4 MB flash / 2 MB PSRAM (USB ID `239a:811b`).
- BME280 breakout on the STEMMA QT port, I2C address 0x77.
- The Feather's own MAX17048 battery gauge also answers on the bus, at 0x36. The
  firmware doesn't read it.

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
reset sequence.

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
sensor sleeps, so self-heating is negligible. The pressure is the raw pressure where
the sensor sits, not corrected to sea level.

### Serial output

One JSON object per line for each reading, and `#`-prefixed status lines:

```
# esp32-temperature-logger firmware 2026.11.19, reading every 60000 ms
# BME280 found at 0x77
{"uptime_ms": 1503, "temperature_c": 21.43, "relative_humidity_percent": 45.20, "pressure_hpa": 1009.81}
```

The board has no clock, so `uptime_ms` (time since boot) is the only time it reports.
A drop in uptime means the board reset. If the sensor stops responding, the firmware
prints a status line and retries every 5 s.

## Host logger

```bash
python3 -m venv ~/pyenv/esp32-logger
~/pyenv/esp32-logger/bin/pip install -e '.[test]'
~/pyenv/esp32-logger/bin/esp32-temperature-logger
```

By default the logger opens the port matching
`/dev/serial/by-id/usb-Adafruit_Feather_ESP32-S3_*` and writes to
`~/Data/misc/esp32-logger`. See `--help` for the options. Opening the port needs
membership of the `dialout` group. If the board is unplugged or resets, the logger
records the disconnect and reopens the port when it comes back.

Output, one folder per local date:

```
~/Data/misc/esp32-logger/2026-11-19/readings.csv
~/Data/misc/esp32-logger/2026-11-19/status.log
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

```bash
~/pyenv/esp32-logger/bin/pytest
```
