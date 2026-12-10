# Device protocol

What the firmware, the laptop logger and the Android app agree on. Version 1.

## Hourly readings over ntfy

On each reading the device joins WiFi, sets its clock by NTP, publishes, then turns
WiFi off again. Readings are taken on multiples of `reading_interval_s` in UTC, so the
default of 3600 s means on the hour.

The device publishes with an HTTP POST to `<ntfy_server>/<ntfy_topic>`, with these
headers:

| header | value |
| --- | --- |
| `X-Priority` | `1` (min), so subscribers in the ntfy app aren't notified |
| `X-Title` | the device name, if it is printable ASCII |
| `Authorization` | `Bearer <ntfy_token>`, only if a token is set |

The request body, which becomes the ntfy message text, is one JSON object:

```json
{
  "format": "esp32-temperature-logger/1",
  "device_id": "00005e005342",
  "device_name": "Living room",
  "firmware": "2026.11.19.2",
  "interval_s": 3600,
  "columns": ["unix_time_s", "temperature_c", "relative_humidity_percent", "pressure_hpa"],
  "readings": [[1763600400, 20.58, 52.61, 1018.80], [1763604000, 20.61, 52.40, 1018.75]]
}
```

- `device_id` is the chip's factory MAC address, in lowercase hex with no separators.
  It never changes.
- `readings` are oldest first. Each one is `[unix time in seconds (UTC), °C, % RH, hPa]`.
  The pressure is the raw pressure where the sensor sits, not corrected to sea level.
- The same reading can appear in several messages. A receiver keeps one row per
  (`device_id`, `unix_time_s`) and ignores repeats.
- Any field a receiver doesn't recognise must be ignored, so fields can be added
  without a version change. Anything incompatible bumps the version in `format`.
- `device_name` follows the setting's rules below (1-32 bytes, no control
  characters), `firmware` is at most 32 bytes with no control characters, and
  `interval_s` follows `reading_interval_s` (60-86400, dividing 86400).

Anyone who knows a topic can post to it, so a receiver should accept only what the
firmware can send. The Android app ignores a message that breaks the rules above,
and skips a reading outside the BME280's range (-40 to 85 °C, 0-100 % RH, 300-1100
hPa) or timed more than 5 minutes after ntfy received its message or more than 366
days before. The device keeps at most 192 unsent readings, at most a day apart, so
nothing it sends is older than that.

### Which readings a message carries

The device keeps up to 192 readings in flash, so they survive a power cut. Each
message carries:

1. **Unsent readings**, oldest first: every reading that hasn't yet been accepted by
   the server.
2. **Repeats**: before those, the newest `repeat_count` readings that were already
   sent (24 by default).

The repeats let a receiver recover from gaps on its own side. ntfy.sh keeps messages
for about 12 hours, and with 24 repeats a receiver that hasn't fetched for 30 hours
still gets every reading back to 36 hours ago. The unsent readings cover outages on
the device's side, such as WiFi or the server being down, for up to about 7 days at
one reading an hour. Beyond that, the oldest readings are dropped.

A message carries at most 80 readings, which keeps it under ntfy's 4096-byte limit.
A longer backlog goes out as several messages in one cycle, at most 4 per cycle; the
rest follow at the next reading. A reading counts as sent once the server answers
HTTP 200.

Readings taken before the clock has ever been set are timestamped once NTP succeeds,
working back from the device's uptime. Only readings with a real timestamp are
saved to flash.

## Commands

The device takes the same text commands over USB serial and over Bluetooth LE. A
command is one line of at most 256 bytes; anything longer is rejected whole, never
run cut short. Every reply is one or more status lines starting with `# ` and always
ends with `# ok` or `# error: <reason>`. The device runs commands only between
publish cycles, so a reply can take a minute or more if a publish or WiFi scan is
running.

| command | effect |
| --- | --- |
| `help` | list the commands |
| `config` | show the settings. The WiFi password and ntfy token are shown only as `(set)` or `(not set)` |
| `config <key> <value>` | set a setting, saved to flash at once. The value is everything after the first space after the key |
| `config <key>` | clear a setting back to its default |
| `status` | clock, stored and unsent reading counts, the last publish result, the Bluetooth setup window |
| `wifi-scan` | list the WiFi networks the device can see, one `# network <rssi dBm> <security> <name>` line each, strongest first. The name goes last because it may contain spaces. 2.4 GHz only |
| `publish-now` | take an extra reading now and run a publish cycle |

### USB serial

The port runs at any baud rate, since it is the ESP32-S3's native USB. Lines end
with `\n`.

- **Once a minute**, a JSON line for the laptop logger:
  `{"uptime_ms": 60012, "temperature_c": 21.43, "relative_humidity_percent": 45.20, "pressure_hpa": 1009.81}`.
  This is separate from the hourly ntfy readings, and can be interleaved with a
  command's reply.
- **Status lines** start with `# `. The firmware version, sensor state and Bluetooth
  setup window are printed at boot and again whenever a host opens the port. Publish
  results and Bluetooth events also appear here. Commands that arrive over
  Bluetooth are logged as the command and, for `config`, the key, never the value.

### Bluetooth LE

The device advertises only while its **setup window** is open:

- always, while `wifi_ssid` isn't set, so a new device needs no button press;
- otherwise from a 2-second hold of the **Boot** button until 5 minutes after the
  later of the hold and the end of the last connection. The window stays open while
  a client is connected.

The NeoPixel pulses blue while the window is open, and is steady blue while a client
is connected. One client can connect at a time.

| | UUID |
| --- | --- |
| service (advertised) | `8788dac3-3ba1-49ad-8660-e74066c41361` |
| command characteristic: write, with response | `b29be453-729e-4d29-be2c-31f255ad3687` |
| reply characteristic: indicate (and read) | `b59034c3-4b5e-4b4a-9274-e3b213760ca9` |

The advertisement carries the service UUID, and the scan response carries the
`device_name`.

- **Sending a command:** write the command line, UTF-8 with a trailing `\n`, to the
  command characteristic. Split it into pieces of any size up to the link's MTU
  minus 3 bytes; 20 bytes always fits. The device joins pieces at line endings.
- **Replies:** subscribe to indications on the reply characteristic. The reply text
  arrives in pieces of up to MTU minus 3 bytes, which don't line up with lines; join
  them and split at `\n`. Only command replies come over Bluetooth, not the
  once-a-minute readings.
- **Security:** both characteristics need an encrypted link. The device has no
  screen or keypad, so pairing is LE Secure Connections "Just Works" with bonding:
  no PIN, and both sides remember the bond (the device keeps up to 3). This keeps
  the WiFi password from anyone listening. It doesn't stop an active attacker who
  connects first during a window you opened; the physical button press is what
  limits that.

## Settings

| key | default | allowed values |
| --- | --- | --- |
| `wifi_ssid` | empty: WiFi off | 1-32 bytes |
| `wifi_password` | empty | 0-63 bytes. It can't be read back |
| `ntfy_server` | `https://ntfy.sh` | starts with `https://` or `http://`, no trailing path |
| `ntfy_topic` | empty: publishing off | 1-64 of `A-Z a-z 0-9 _ -` |
| `ntfy_token` | empty | 0-128 bytes. It can't be read back |
| `device_name` | `esp32-` + last 4 hex digits of `device_id` | 1-32 bytes, no control characters. Also the Bluetooth name |
| `reading_interval_s` | `3600` | 60-86400, and it must divide 86400 |
| `repeat_count` | `24` | 0-48 |

The settings and Bluetooth bonds are stored in the ESP32's flash without
encryption. Anyone with physical access to the board can read them.
