// Reads a BME280 on the STEMMA QT port of an Adafruit Feather ESP32-S3.
//
// - Once a minute it prints a reading as a JSON line on the USB serial port, for the
//   laptop logger.
// - Every reading_interval_s (on the hour by default) it stores a reading, joins WiFi,
//   sets the clock by NTP, publishes unsent and recent readings to ntfy, then turns
//   WiFi off again. The radio stays off between readings, away from the sensor.
// - Settings are changed with commands on the USB serial port, or the same commands
//   over Bluetooth LE while the setup window is open: always while WiFi isn't set up,
//   otherwise for 5 minutes after holding the Boot button for 2 seconds. The NeoPixel
//   pulses blue while the window is open and stays blue while a client is connected.
//
// docs/protocol.md describes the message format, the commands and the settings.
//
// The BME280 runs in forced mode with 1x oversampling and the IIR filter off, Bosch's
// "weather monitoring" setting: one conversion per reading and the sensor sleeps in
// between, so self-heating is negligible. Pressure is the raw station pressure, not
// corrected to sea level.

#include <Adafruit_BME280.h>
#include <Arduino.h>
#include <Wire.h>
#include <esp_mac.h>
#include <esp_timer.h>

#include <cmath>
#include <ctime>
#include <string>
#include <vector>

#include "ble_setup.h"
#include "device_config.h"
#include "line_assembler.h"
#include "message_builder.h"
#include "network_publisher.h"
#include "reading_store.h"
#include "setup_window.h"
#include "storage.h"
#include "wifi_scan_list.h"

#if !defined(PIN_I2C_POWER) || !defined(PIN_NEOPIXEL) || !defined(NEOPIXEL_POWER)
#error "This sketch expects the Adafruit Feather ESP32-S3 board variant"
#endif

namespace {

constexpr char firmware_version[] = "2026.11.19.4";
constexpr uint8_t bme280_address = 0x77;
constexpr uint32_t usb_reading_interval_ms = 60000;
constexpr uint32_t sensor_retry_interval_ms = 5000;
constexpr uint32_t wifi_connect_timeout_ms = 20000;
constexpr uint32_t clock_sync_timeout_ms = 10000;
constexpr size_t max_messages_per_cycle = 4;
constexpr size_t max_command_length = 256;
constexpr uint32_t led_update_interval_ms = 40;
constexpr uint32_t led_pulse_period_ms = 2000;
constexpr uint8_t led_peak_brightness = 40;

// Where status lines go: command replies return to the channel the command came in
// on; everything else goes to USB.
enum class ReplyChannel { usb, bluetooth };

struct SensorValues {
  float temperature_c = 0;
  float relative_humidity_percent = 0;
  float pressure_hpa = 0;
};

Adafruit_BME280 bme280;
bool sensor_ready = false;
bool host_was_connected = false;
bool usb_reading_due_now = true;
uint32_t last_usb_reading_ms = 0;
uint32_t last_sensor_attempt_ms = 0;

std::string device_id;
DeviceConfig config;
ReadingStore reading_store;
bool publish_due_at_boot = false;
uint32_t next_reading_unix_s = 0;    // the schedule once the clock is set; 0 = not yet worked out
uint32_t next_reading_uptime_s = 0;  // the schedule until then; 0 = not yet worked out
std::string last_publish_result = "none since boot";
ReplyChannel reply_channel = ReplyChannel::usb;
LineAssembler usb_line_assembler(max_command_length);
LineAssembler bluetooth_line_assembler(max_command_length);
SetupWindow setup_window;
bool setup_led_on = false;
uint32_t last_led_update_ms = 0;

uint64_t uptime_ms() { return static_cast<uint64_t>(esp_timer_get_time() / 1000); }
uint32_t uptime_s() { return static_cast<uint32_t>(esp_timer_get_time() / 1000000); }

std::string read_device_id() {
  uint8_t mac[6] = {};
  esp_efuse_mac_get_default(mac);
  char formatted[13];
  snprintf(formatted, sizeof(formatted), "%02x%02x%02x%02x%02x%02x", mac[0], mac[1], mac[2], mac[3], mac[4],
           mac[5]);
  return formatted;
}

std::string format_utc(uint32_t unix_time_s) {
  const time_t time_value = unix_time_s;
  struct tm utc_time;
  gmtime_r(&time_value, &utc_time);
  char formatted[24];
  strftime(formatted, sizeof(formatted), "%Y-%m-%dT%H:%M:%SZ", &utc_time);
  return formatted;
}

// "1 reading", "2 readings".
std::string count_of(size_t count, const char* singular, const char* plural) {
  return std::to_string(count) + " " + (count == 1 ? singular : plural);
}

void print_status(const std::string& message) {
  const std::string line = "# " + message + "\n";
  if (reply_channel == ReplyChannel::bluetooth) {
    ble_setup::send_text(line);
  } else {
    Serial.print(line.c_str());
  }
}

// ---- Sensor ----

bool sensor_acknowledges() {
  Wire.beginTransmission(bme280_address);
  return Wire.endTransmission() == 0;
}

bool start_sensor() {
  if (!bme280.begin(bme280_address, &Wire)) {
    return false;
  }
  bme280.setSampling(Adafruit_BME280::MODE_FORCED,
                     Adafruit_BME280::SAMPLING_X1,  // temperature
                     Adafruit_BME280::SAMPLING_X1,  // pressure
                     Adafruit_BME280::SAMPLING_X1,  // humidity
                     Adafruit_BME280::FILTER_OFF);
  return true;
}

std::string bme280_address_text() {
  char text[8];
  snprintf(text, sizeof(text), "0x%02X", bme280_address);
  return text;
}

void print_sensor_state() {
  if (sensor_ready) {
    print_status("BME280 found at " + bme280_address_text());
  } else {
    print_status("BME280 not found at " + bme280_address_text() + ", retrying every " +
                 std::to_string(sensor_retry_interval_ms) + " ms");
  }
}

void try_to_start_sensor() {
  last_sensor_attempt_ms = millis();
  sensor_ready = start_sensor();
  print_sensor_state();
  if (sensor_ready) {
    usb_reading_due_now = true;
  }
}

void mark_sensor_lost(const char* reason) {
  print_status(std::string("BME280 lost (") + reason + "), retrying every " +
               std::to_string(sensor_retry_interval_ms) + " ms");
  sensor_ready = false;
  last_sensor_attempt_ms = millis();
}

bool read_sensor(SensorValues& values) {
  if (!sensor_ready) {
    return false;
  }
  if (!sensor_acknowledges()) {
    mark_sensor_lost("no I2C acknowledge");
    return false;
  }
  if (!bme280.takeForcedMeasurement()) {
    mark_sensor_lost("forced measurement timed out");
    return false;
  }
  values.temperature_c = bme280.readTemperature();
  values.relative_humidity_percent = bme280.readHumidity();
  values.pressure_hpa = bme280.readPressure() / 100.0f;
  if (!std::isfinite(values.temperature_c) || !std::isfinite(values.relative_humidity_percent) ||
      !std::isfinite(values.pressure_hpa)) {
    print_status("BME280 returned a skipped measurement, reading dropped");
    return false;
  }
  return true;
}

void print_usb_reading() {
  SensorValues values;
  if (!read_sensor(values)) {
    return;
  }
  Serial.printf(
      "{\"uptime_ms\": %llu, \"temperature_c\": %.2f, \"relative_humidity_percent\": %.2f, "
      "\"pressure_hpa\": %.2f}\n",
      static_cast<unsigned long long>(uptime_ms()), values.temperature_c, values.relative_humidity_percent,
      values.pressure_hpa);
}

// ---- Stored readings and publishing ----

std::string describe_setup_window() {
  if (!setup_window.is_open()) {
    return "bluetooth setup closed (hold Boot for 2 s to open it)";
  }
  if (ble_setup::client_connected()) {
    return "bluetooth setup open, client connected";
  }
  return config.wifi_configured() ? "bluetooth setup open, closes 5 minutes after the last connection"
                                  : "bluetooth setup open until WiFi is set up";
}

void print_startup_summary() {
  print_status(std::string("esp32-temperature-logger firmware ") + firmware_version + ", device " + device_id +
               " (" + config.device_name + ")");
  print_sensor_state();
  if (!config.publishing_configured()) {
    print_status(config.wifi_configured() ? "publishing off: ntfy_topic not set"
                                          : "publishing off: wifi_ssid not set");
  }
  print_status(describe_setup_window());
}

void save_reading_store() {
  if (!save_readings(reading_store)) {
    print_status("could not save the readings to flash");
  }
}

void take_stored_reading() {
  SensorValues values;
  if (!read_sensor(values)) {
    print_status("scheduled reading skipped: sensor not available");
    return;
  }
  StoredReading reading;
  reading.uptime_s = uptime_s();
  reading.unix_time_s = clock_is_set() ? static_cast<uint32_t>(time(nullptr)) : 0;
  reading.temperature_c = values.temperature_c;
  reading.relative_humidity_percent = values.relative_humidity_percent;
  reading.pressure_hpa = values.pressure_hpa;
  const size_t dropped_before = reading_store.dropped_count();
  reading_store.add(reading);
  if (reading_store.dropped_count() > dropped_before) {
    print_status("reading store full, dropped the oldest reading");
  }
  if (reading.unix_time_s != 0) {
    save_reading_store();
  }
}

std::string run_publish_cycle() {
  if (!config.wifi_configured()) {
    return "skipped, wifi_ssid not set";
  }
  if (!config.publishing_configured()) {
    return "skipped, ntfy_topic not set";
  }
  std::string error_message;
  if (!connect_wifi(config, wifi_connect_timeout_ms, error_message)) {
    turn_wifi_off();
    return "failed, WiFi " + error_message;
  }
  const bool clock_was_set = clock_is_set();
  if (!sync_clock(clock_sync_timeout_ms)) {
    if (!clock_was_set) {
      turn_wifi_off();
      return "failed, no NTP answer and the clock isn't set";
    }
    print_status("no NTP answer, keeping the current clock");
  }
  const size_t newly_timestamped = reading_store.assign_times(static_cast<uint32_t>(time(nullptr)), uptime_s());
  if (newly_timestamped > 0) {
    print_status("timestamped " + count_of(newly_timestamped, "reading", "readings") +
                 " taken before the clock was set");
  }

  MessageIdentity identity;
  identity.device_id = device_id;
  identity.device_name = config.device_name;
  identity.firmware_version = firmware_version;
  identity.interval_s = config.reading_interval_s;
  const std::string title = title_header_value(config.device_name);

  size_t messages_sent = 0;
  size_t new_readings_sent = 0;
  std::string failure;
  for (size_t message_number = 0; message_number < max_messages_per_cycle; ++message_number) {
    const std::vector<size_t> indices =
        reading_store.select_for_message(config.repeat_count, max_readings_per_message);
    if (indices.empty()) {
      break;
    }
    std::vector<StoredReading> readings;
    size_t new_in_message = 0;
    for (const size_t index : indices) {
      readings.push_back(reading_store.at(index));
      if (!reading_store.at(index).sent) {
        ++new_in_message;
      }
    }
    const std::string body = build_message(identity, readings);
    if (body.size() > ntfy_message_size_limit) {
      failure = "message too large (" + std::to_string(body.size()) + " bytes)";
      break;
    }
    if (post_message(config, body, title, error_message) != 200) {
      failure = error_message;
      break;
    }
    reading_store.mark_sent(indices, config.repeat_count);
    ++messages_sent;
    new_readings_sent += new_in_message;
  }
  save_reading_store();
  turn_wifi_off();

  const std::string sent_summary = "sent " + count_of(new_readings_sent, "new reading", "new readings") + " in " +
                                   count_of(messages_sent, "message", "messages");
  std::string result;
  if (failure.empty() && messages_sent == 0) {
    result = "nothing new to send";
  } else if (failure.empty()) {
    result = sent_summary;
  } else if (messages_sent == 0) {
    result = "failed, " + failure;
  } else {
    result = sent_summary + ", then failed, " + failure;
  }
  const size_t still_unsent = reading_store.unsent_count();
  if (still_unsent > 0) {
    result += ", " + std::to_string(still_unsent) + " still unsent";
  }
  return result;
}

void publish_and_report() {
  last_publish_result = run_publish_cycle();
  if (clock_is_set()) {
    last_publish_result = format_utc(static_cast<uint32_t>(time(nullptr))) + " " + last_publish_result;
  }
  print_status("publish " + last_publish_result);
}

void reset_schedule() {
  next_reading_unix_s = 0;
  next_reading_uptime_s = 0;
}

void run_reading_schedule() {
  const uint32_t interval_s = config.reading_interval_s;
  bool reading_due = false;
  if (clock_is_set()) {
    // Readings fall on multiples of the interval in UTC: on the hour for 3600 s.
    const uint32_t now_unix_s = static_cast<uint32_t>(time(nullptr));
    if (next_reading_unix_s == 0) {
      next_reading_unix_s = (now_unix_s / interval_s + 1) * interval_s;
    }
    if (now_unix_s >= next_reading_unix_s) {
      next_reading_unix_s = (now_unix_s / interval_s + 1) * interval_s;
      reading_due = true;
    }
  } else {
    const uint32_t now_uptime_s = uptime_s();
    if (next_reading_uptime_s == 0) {
      next_reading_uptime_s = now_uptime_s + interval_s;
    }
    if (now_uptime_s >= next_reading_uptime_s) {
      next_reading_uptime_s = now_uptime_s + interval_s;
      reading_due = true;
    }
  }
  if (reading_due) {
    take_stored_reading();
    publish_and_report();
  }
}

// ---- Serial commands ----

void print_status_report() {
  print_status("device " + device_id + " (" + config.device_name + "), firmware " + firmware_version);
  print_status("uptime " + std::to_string(uptime_s()) + " s, free heap " + std::to_string(ESP.getFreeHeap()) +
               " bytes");
  if (clock_is_set()) {
    print_status("clock " + format_utc(static_cast<uint32_t>(time(nullptr))));
  } else {
    print_status("clock not set");
  }
  print_status("stored readings " + std::to_string(reading_store.size()) + ", unsent " +
               std::to_string(reading_store.unsent_count()) + ", dropped since boot " +
               std::to_string(reading_store.dropped_count()));
  if (clock_is_set()) {
    // The schedule switches to clock time on the next pass of loop() after the clock is set.
    const uint32_t interval_s = config.reading_interval_s;
    const uint32_t next_unix_s = next_reading_unix_s != 0
                                     ? next_reading_unix_s
                                     : (static_cast<uint32_t>(time(nullptr)) / interval_s + 1) * interval_s;
    print_status("next reading " + format_utc(next_unix_s));
  } else if (next_reading_uptime_s != 0) {
    print_status("next reading at uptime " + std::to_string(next_reading_uptime_s) + " s");
  }
  print_status("last publish " + last_publish_result);
  print_status(describe_setup_window());
}

void print_wifi_networks() {
  const std::vector<ScannedNetwork> networks = strongest_per_network(scan_wifi_networks());
  for (const ScannedNetwork& network : networks) {
    print_status(format_scanned_network(network));
  }
  print_status(count_of(networks.size(), "network", "networks") + " found");
}

void run_config_command(const std::string& arguments) {
  if (arguments.empty()) {
    for (const std::string& key : config_keys()) {
      print_status(key + " " + config_value_for_display(config, key));
    }
    print_status("ok");
    return;
  }
  const size_t key_end = arguments.find(' ');
  const std::string key = arguments.substr(0, key_end);
  const std::string value = key_end == std::string::npos ? "" : arguments.substr(key_end + 1);
  DeviceConfig updated_config = config;
  std::string error_message;
  if (!set_config_value(updated_config, device_id, key, value, error_message)) {
    print_status("error: " + error_message);
    return;
  }
  if (!save_config(updated_config)) {
    print_status("error: could not save the settings to flash");
    return;
  }
  config = updated_config;
  if (key == "reading_interval_s") {
    reset_schedule();
  } else if (key == "device_name") {
    ble_setup::set_device_name(config.device_name);
  }
  print_status(key + " " + config_value_for_display(config, key));
  print_status("ok");
}

void run_command(const std::string& line) {
  const size_t command_end = line.find(' ');
  const std::string command = line.substr(0, command_end);
  const std::string arguments = command_end == std::string::npos ? "" : line.substr(command_end + 1);
  if (command == "help") {
    print_status("commands: help | config | config <key> [value] | status | wifi-scan | publish-now");
    print_status("settings: wifi_ssid wifi_password ntfy_server ntfy_topic ntfy_token device_name "
                 "reading_interval_s repeat_count");
    print_status("ok");
  } else if (command == "config") {
    run_config_command(arguments);
  } else if (command == "status") {
    print_status_report();
    print_status("ok");
  } else if (command == "wifi-scan") {
    print_wifi_networks();
    print_status("ok");
  } else if (command == "publish-now") {
    take_stored_reading();
    publish_and_report();
    print_status("ok");
  } else {
    print_status("error: unknown command " + command + " (try help)");
  }
}

void run_assembled_lines(const std::vector<AssembledLine>& lines) {
  for (const AssembledLine& line : lines) {
    if (line.too_long) {
      print_status("error: command longer than " + std::to_string(max_command_length) + " bytes");
    } else {
      run_command(line.text);
    }
  }
}

void read_serial_commands() {
  char received[64];
  size_t received_count = 0;
  while (Serial.available() > 0 && received_count < sizeof(received)) {
    received[received_count++] = static_cast<char>(Serial.read());
  }
  if (received_count > 0) {
    run_assembled_lines(usb_line_assembler.feed(received, received_count));
  }
}

// The command and, for config, the key: never the value, which may be a password.
std::string describe_command_for_log(const std::string& line) {
  const size_t command_end = line.find(' ');
  if (command_end == std::string::npos || line.compare(0, command_end, "config") != 0) {
    return line.substr(0, command_end);
  }
  const size_t key_end = line.find(' ', command_end + 1);
  return line.substr(0, key_end);
}

void read_bluetooth_commands() {
  const std::string received = ble_setup::take_received_bytes();
  if (received.empty()) {
    return;
  }
  for (const AssembledLine& line : bluetooth_line_assembler.feed(received.data(), received.size())) {
    print_status("bluetooth command: " + (line.too_long ? std::string("(too long)") : describe_command_for_log(line.text)));
    reply_channel = ReplyChannel::bluetooth;
    run_assembled_lines({line});
    reply_channel = ReplyChannel::usb;
  }
}

void report_bluetooth_events() {
  ble_setup::Event event;
  while (ble_setup::next_event(event)) {
    const std::string peer = event.peer_address;
    switch (event.type) {
      case ble_setup::EventType::connected:
        print_status("bluetooth connected: " + peer);
        break;
      case ble_setup::EventType::disconnected:
        print_status("bluetooth disconnected: " + peer);
        bluetooth_line_assembler.clear();
        break;
      case ble_setup::EventType::paired:
        print_status("bluetooth link encrypted: " + peer);
        break;
      case ble_setup::EventType::pairing_failed:
        print_status("bluetooth pairing failed: " + peer + " (status " + std::to_string(event.status) + ")");
        break;
    }
  }
}

// ---- Setup window and LED ----

void set_setup_led(uint8_t blue) {
  if (!setup_led_on) {
    digitalWrite(NEOPIXEL_POWER, NEOPIXEL_POWER_ON);
    setup_led_on = true;
  }
  rgbLedWrite(PIN_NEOPIXEL, 0, 0, blue);
}

void turn_setup_led_off() {
  if (setup_led_on) {
    rgbLedWrite(PIN_NEOPIXEL, 0, 0, 0);
    digitalWrite(NEOPIXEL_POWER, !NEOPIXEL_POWER_ON);
    setup_led_on = false;
  }
}

void update_setup_led(uint32_t now_ms) {
  if (!setup_window.is_open()) {
    turn_setup_led_off();
    return;
  }
  if (setup_led_on && now_ms - last_led_update_ms < led_update_interval_ms) {
    return;
  }
  last_led_update_ms = now_ms;
  if (ble_setup::client_connected()) {
    set_setup_led(led_peak_brightness);
    return;
  }
  // A triangle wave: dim to bright and back over led_pulse_period_ms.
  const uint32_t half_period_ms = led_pulse_period_ms / 2;
  const uint32_t phase_ms = now_ms % led_pulse_period_ms;
  const uint32_t rise_ms = phase_ms < half_period_ms ? phase_ms : led_pulse_period_ms - phase_ms;
  set_setup_led(static_cast<uint8_t>(2 + rise_ms * (led_peak_brightness - 2) / half_period_ms));
}

void update_setup_window(uint32_t now_ms) {
  const bool boot_button_pressed = digitalRead(BOOT_PIN) == LOW;
  const SetupWindow::Change change =
      setup_window.update(now_ms, boot_button_pressed, !config.wifi_configured(), ble_setup::client_connected());
  if (change != SetupWindow::Change::none) {
    print_status(describe_setup_window());
  }
  ble_setup::update_advertising(setup_window.is_open());
  update_setup_led(now_ms);
}

}  // namespace

void setup() {
  Serial.begin(115200);
  // Writes return at once when no host has the port open; with a host, wait up to
  // 100 ms for buffer space so bursts of status lines aren't dropped.
  Serial.setTxTimeoutMs(100);

  // The STEMMA QT port is powered through a switch on PIN_I2C_POWER. The board variant
  // normally turns it on, but don't depend on that.
  pinMode(PIN_I2C_POWER, OUTPUT);
  digitalWrite(PIN_I2C_POWER, HIGH);
  pinMode(BOOT_PIN, INPUT_PULLUP);
  pinMode(NEOPIXEL_POWER, OUTPUT);
  digitalWrite(NEOPIXEL_POWER, !NEOPIXEL_POWER_ON);
  delay(10);

  device_id = read_device_id();
  config = load_config(device_id);
  load_readings(reading_store);

  Wire.begin();
  try_to_start_sensor();
  ble_setup::begin(config.device_name);
  update_setup_window(millis());
  print_startup_summary();
  publish_due_at_boot = config.publishing_configured();
}

void loop() {
  // The USB serial port counts as connected once the host asserts DTR and RTS.
  const bool host_connected = static_cast<bool>(Serial);
  if (host_connected && !host_was_connected) {
    print_startup_summary();
  }
  host_was_connected = host_connected;

  read_serial_commands();
  report_bluetooth_events();
  read_bluetooth_commands();
  update_setup_window(millis());

  const uint32_t now_ms = millis();
  if (!sensor_ready) {
    if (now_ms - last_sensor_attempt_ms >= sensor_retry_interval_ms) {
      try_to_start_sensor();
    }
  } else if (usb_reading_due_now || now_ms - last_usb_reading_ms >= usb_reading_interval_ms) {
    usb_reading_due_now = false;
    last_usb_reading_ms = now_ms;
    print_usb_reading();
  }

  if (publish_due_at_boot) {
    // Sets the clock and sends anything left unsent before a power cut.
    publish_due_at_boot = false;
    publish_and_report();
  }
  run_reading_schedule();
  delay(10);
}
