// Reads a BME280 on the STEMMA QT port of an Adafruit Feather ESP32-S3 and prints
// each reading as one JSON object per line on the USB serial port.
//
// Line format (one reading at boot, then one every reading_interval_ms):
//   {"uptime_ms": 60012, "temperature_c": 21.43, "relative_humidity_percent": 45.20, "pressure_hpa": 1009.81}
// Status messages start with "# " and are never JSON. The firmware version and sensor
// state are printed at boot and again whenever a host opens the port, because a host
// usually connects after the boot lines have already been dropped.
//
// The BME280 runs in forced mode with 1x oversampling and the IIR filter off, Bosch's
// "weather monitoring" setting: one conversion per reading and the sensor sleeps in
// between, so self-heating is negligible. Pressure is the raw station pressure, not
// corrected to sea level.

#include <Adafruit_BME280.h>
#include <Arduino.h>
#include <Wire.h>
#include <esp_timer.h>

#include <cmath>

#ifndef PIN_I2C_POWER
#error "PIN_I2C_POWER is not defined: this sketch expects the Adafruit Feather ESP32-S3 board variant"
#endif

namespace {

constexpr char firmware_version[] = "2026.11.19";
constexpr uint8_t bme280_address = 0x77;
constexpr uint32_t reading_interval_ms = 60000;
constexpr uint32_t sensor_retry_interval_ms = 5000;

Adafruit_BME280 bme280;
bool sensor_ready = false;
bool host_was_connected = false;
bool reading_due_now = true;
uint32_t last_reading_ms = 0;
uint32_t last_sensor_attempt_ms = 0;

uint64_t uptime_ms() { return static_cast<uint64_t>(esp_timer_get_time() / 1000); }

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

void try_to_start_sensor() {
  last_sensor_attempt_ms = millis();
  sensor_ready = start_sensor();
  if (sensor_ready) {
    Serial.printf("# BME280 found at 0x%02X\n", bme280_address);
    reading_due_now = true;
  } else {
    Serial.printf("# BME280 not found at 0x%02X, retrying every %lu ms\n", bme280_address,
                  static_cast<unsigned long>(sensor_retry_interval_ms));
  }
}

void print_status_summary() {
  Serial.printf("# esp32-temperature-logger firmware %s, reading every %lu ms\n",
                firmware_version, static_cast<unsigned long>(reading_interval_ms));
  if (sensor_ready) {
    Serial.printf("# BME280 found at 0x%02X\n", bme280_address);
  } else {
    Serial.printf("# BME280 not found at 0x%02X, retrying every %lu ms\n", bme280_address,
                  static_cast<unsigned long>(sensor_retry_interval_ms));
  }
}

void mark_sensor_lost(const char* reason) {
  Serial.printf("# BME280 lost (%s), retrying every %lu ms\n", reason,
                static_cast<unsigned long>(sensor_retry_interval_ms));
  sensor_ready = false;
  last_sensor_attempt_ms = millis();
}

void take_and_print_reading() {
  if (!sensor_acknowledges()) {
    mark_sensor_lost("no I2C acknowledge");
    return;
  }
  if (!bme280.takeForcedMeasurement()) {
    mark_sensor_lost("forced measurement timed out");
    return;
  }
  const float temperature_c = bme280.readTemperature();
  const float relative_humidity_percent = bme280.readHumidity();
  const float pressure_hpa = bme280.readPressure() / 100.0f;
  if (std::isnan(temperature_c) || std::isnan(relative_humidity_percent) ||
      std::isnan(pressure_hpa)) {
    Serial.println("# BME280 returned a skipped measurement, reading dropped");
    return;
  }
  Serial.printf(
      "{\"uptime_ms\": %llu, \"temperature_c\": %.2f, \"relative_humidity_percent\": %.2f, "
      "\"pressure_hpa\": %.2f}\n",
      static_cast<unsigned long long>(uptime_ms()), temperature_c, relative_humidity_percent,
      pressure_hpa);
}

}  // namespace

void setup() {
  Serial.begin(115200);
  // Without a host reading the port, don't let prints block the loop.
  Serial.setTxTimeoutMs(0);

  // The STEMMA QT port is powered through a switch on PIN_I2C_POWER. The board variant
  // normally turns it on, but don't depend on that.
  pinMode(PIN_I2C_POWER, OUTPUT);
  digitalWrite(PIN_I2C_POWER, HIGH);
  delay(10);

  Wire.begin();
  Serial.printf("# esp32-temperature-logger firmware %s, reading every %lu ms\n",
                firmware_version, static_cast<unsigned long>(reading_interval_ms));
  try_to_start_sensor();
}

void loop() {
  // The USB serial port counts as connected once the host asserts DTR and RTS.
  const bool host_connected = static_cast<bool>(Serial);
  if (host_connected && !host_was_connected) {
    print_status_summary();
  }
  host_was_connected = host_connected;

  const uint32_t now_ms = millis();
  if (!sensor_ready) {
    if (now_ms - last_sensor_attempt_ms >= sensor_retry_interval_ms) {
      try_to_start_sensor();
    }
  } else if (reading_due_now || now_ms - last_reading_ms >= reading_interval_ms) {
    reading_due_now = false;
    last_reading_ms = now_ms;
    take_and_print_reading();
  }
  delay(10);
}
