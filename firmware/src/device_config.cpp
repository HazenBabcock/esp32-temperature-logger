#include "device_config.h"

#include <cerrno>
#include <cstdlib>

namespace {

constexpr uint32_t seconds_per_day = 86400;

bool parse_unsigned(const std::string& text, uint32_t& parsed_value) {
  if (text.empty() || text.size() > 10) {
    return false;
  }
  for (const char character : text) {
    if (character < '0' || character > '9') {
      return false;
    }
  }
  errno = 0;
  const unsigned long long value = std::strtoull(text.c_str(), nullptr, 10);
  if (errno != 0 || value > UINT32_MAX) {
    return false;
  }
  parsed_value = static_cast<uint32_t>(value);
  return true;
}

bool is_topic_character(const char character) {
  return (character >= 'a' && character <= 'z') || (character >= 'A' && character <= 'Z') ||
         (character >= '0' && character <= '9') || character == '_' || character == '-';
}

bool valid_server(const std::string& server) {
  std::string host_and_port;
  if (server.rfind("https://", 0) == 0) {
    host_and_port = server.substr(8);
  } else if (server.rfind("http://", 0) == 0) {
    host_and_port = server.substr(7);
  } else {
    return false;
  }
  if (host_and_port.empty() || host_and_port.size() > 120) {
    return false;
  }
  for (const char character : host_and_port) {
    if (character == '/' || character == ' ' || character < 0x21 || character > 0x7e) {
      return false;
    }
  }
  return true;
}

}  // namespace

const std::vector<std::string>& config_keys() {
  static const std::vector<std::string> keys = {
      "wifi_ssid",  "wifi_password", "ntfy_server",        "ntfy_topic",
      "ntfy_token", "device_name",   "reading_interval_s", "repeat_count",
  };
  return keys;
}

DeviceConfig default_config(const std::string& device_id) {
  DeviceConfig config;
  const std::string id_suffix = device_id.size() >= 4 ? device_id.substr(device_id.size() - 4) : device_id;
  config.device_name = "esp32-" + id_suffix;
  return config;
}

bool set_config_value(DeviceConfig& config, const std::string& device_id, const std::string& key,
                      const std::string& value, std::string& error_message) {
  const DeviceConfig defaults = default_config(device_id);
  if (key == "wifi_ssid") {
    if (value.size() > 32) {
      error_message = "wifi_ssid is longer than 32 bytes";
      return false;
    }
    config.wifi_ssid = value;
  } else if (key == "wifi_password") {
    if (value.size() > 63) {
      error_message = "wifi_password is longer than 63 bytes";
      return false;
    }
    config.wifi_password = value;
  } else if (key == "ntfy_server") {
    const std::string server = value.empty() ? defaults.ntfy_server : value;
    if (!valid_server(server)) {
      error_message = "ntfy_server must be https://host or http://host, with no path";
      return false;
    }
    config.ntfy_server = server;
  } else if (key == "ntfy_topic") {
    if (value.size() > 64) {
      error_message = "ntfy_topic is longer than 64 characters";
      return false;
    }
    for (const char character : value) {
      if (!is_topic_character(character)) {
        error_message = "ntfy_topic may only contain A-Z a-z 0-9 _ -";
        return false;
      }
    }
    config.ntfy_topic = value;
  } else if (key == "ntfy_token") {
    if (value.size() > 128) {
      error_message = "ntfy_token is longer than 128 bytes";
      return false;
    }
    config.ntfy_token = value;
  } else if (key == "device_name") {
    const std::string name = value.empty() ? defaults.device_name : value;
    if (name.size() > 32) {
      error_message = "device_name is longer than 32 bytes";
      return false;
    }
    for (const char character : name) {
      if (static_cast<unsigned char>(character) < 0x20 || character == 0x7f) {
        error_message = "device_name contains a control character";
        return false;
      }
    }
    config.device_name = name;
  } else if (key == "reading_interval_s") {
    uint32_t interval_s = defaults.reading_interval_s;
    if (!value.empty() && !parse_unsigned(value, interval_s)) {
      error_message = "reading_interval_s must be a whole number of seconds";
      return false;
    }
    if (interval_s < 60 || interval_s > seconds_per_day || seconds_per_day % interval_s != 0) {
      error_message = "reading_interval_s must be 60-86400 and divide 86400";
      return false;
    }
    config.reading_interval_s = interval_s;
  } else if (key == "repeat_count") {
    uint32_t repeat_count = defaults.repeat_count;
    if (!value.empty() && !parse_unsigned(value, repeat_count)) {
      error_message = "repeat_count must be a whole number";
      return false;
    }
    if (repeat_count > 48) {
      error_message = "repeat_count must be 0-48";
      return false;
    }
    config.repeat_count = repeat_count;
  } else {
    error_message = "unknown setting " + key;
    return false;
  }
  return true;
}

std::string config_value_for_display(const DeviceConfig& config, const std::string& key) {
  if (key == "wifi_ssid") return config.wifi_ssid;
  if (key == "wifi_password") return config.wifi_password.empty() ? "(not set)" : "(set)";
  if (key == "ntfy_server") return config.ntfy_server;
  if (key == "ntfy_topic") return config.ntfy_topic;
  if (key == "ntfy_token") return config.ntfy_token.empty() ? "(not set)" : "(set)";
  if (key == "device_name") return config.device_name;
  if (key == "reading_interval_s") return std::to_string(config.reading_interval_s);
  if (key == "repeat_count") return std::to_string(config.repeat_count);
  return "";
}
