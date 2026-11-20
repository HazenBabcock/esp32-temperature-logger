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
  "device_id": "98c3776161a0",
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

## USB serial

The port runs at any baud rate, since it is the ESP32-S3's native USB. Lines end
with `\n`.

### Output

- **Once a minute**, a JSON line for the laptop logger:
  `{"uptime_ms": 60012, "temperature_c": 21.43, "relative_humidity_percent": 45.20, "pressure_hpa": 1009.81}`.
  This is separate from the hourly ntfy readings.
- **Status lines** start with `# `. The firmware version and sensor state are
  printed at boot and again whenever a host opens the port. Publish results also
  appear here.

### Commands

Commands are a single line. Every reply is one or more status lines and always ends
with `# ok` or `# error: <reason>`. The once-a-minute JSON lines can be interleaved
with a reply.

| command | effect |
| --- | --- |
| `help` | list the commands |
| `config` | show the settings. The WiFi password and ntfy token are shown only as `(set)` or `(not set)` |
| `config <key> <value>` | set a setting, saved to flash at once. The value is everything after the first space after the key |
| `config <key>` | clear a setting back to its default |
| `status` | clock, stored and unsent reading counts, the last publish result |
| `publish-now` | take an extra reading now and run a publish cycle |

### Settings

| key | default | allowed values |
| --- | --- | --- |
| `wifi_ssid` | empty: WiFi off | 1-32 bytes |
| `wifi_password` | empty | 0-63 bytes. It can't be read back |
| `ntfy_server` | `https://ntfy.sh` | starts with `https://` or `http://`, no trailing path |
| `ntfy_topic` | empty: publishing off | 1-64 of `A-Z a-z 0-9 _ -` |
| `ntfy_token` | empty | 0-128 bytes. It can't be read back |
| `device_name` | `esp32-` + last 4 hex digits of `device_id` | 1-32 bytes |
| `reading_interval_s` | `3600` | 60-86400, and it must divide 86400 |
| `repeat_count` | `24` | 0-48 |

The settings are stored in the ESP32's flash without encryption. Anyone with
physical access to the board can read them.
