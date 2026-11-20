#include "message_builder.h"

#include <cmath>
#include <cstdio>

namespace {

// JSON has no NaN or infinity; the firmware never stores them, but don't emit bad JSON.
void append_fixed(std::string& text, float value) {
  if (!std::isfinite(value)) {
    text += "null";
    return;
  }
  char formatted[24];
  std::snprintf(formatted, sizeof(formatted), "%.2f", static_cast<double>(value));
  text += formatted;
}

}  // namespace

std::string json_escape(const std::string& text) {
  std::string escaped;
  escaped.reserve(text.size() + 8);
  for (const char character : text) {
    const unsigned char byte = static_cast<unsigned char>(character);
    if (character == '"') {
      escaped += "\\\"";
    } else if (character == '\\') {
      escaped += "\\\\";
    } else if (byte < 0x20) {
      char escape_sequence[8];
      std::snprintf(escape_sequence, sizeof(escape_sequence), "\\u%04x", byte);
      escaped += escape_sequence;
    } else {
      escaped += character;
    }
  }
  return escaped;
}

std::string build_message(const MessageIdentity& identity, const std::vector<StoredReading>& readings) {
  std::string message;
  message.reserve(256 + readings.size() * 40);
  message += "{\"format\":\"";
  message += message_format;
  message += "\",\"device_id\":\"";
  message += json_escape(identity.device_id);
  message += "\",\"device_name\":\"";
  message += json_escape(identity.device_name);
  message += "\",\"firmware\":\"";
  message += json_escape(identity.firmware_version);
  message += "\",\"interval_s\":";
  message += std::to_string(identity.interval_s);
  message += ",\"columns\":[\"unix_time_s\",\"temperature_c\",\"relative_humidity_percent\",\"pressure_hpa\"]";
  message += ",\"readings\":[";
  for (size_t index = 0; index < readings.size(); ++index) {
    const StoredReading& reading = readings[index];
    if (index > 0) {
      message += ',';
    }
    message += '[';
    message += std::to_string(reading.unix_time_s);
    message += ',';
    append_fixed(message, reading.temperature_c);
    message += ',';
    append_fixed(message, reading.relative_humidity_percent);
    message += ',';
    append_fixed(message, reading.pressure_hpa);
    message += ']';
  }
  message += "]}";
  return message;
}

std::string title_header_value(const std::string& device_name) {
  for (const char character : device_name) {
    if (character < 0x20 || character > 0x7e) {
      return "";
    }
  }
  return device_name;
}
