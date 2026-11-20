// The device's settings and their validation. Plain C++ so it can be unit tested on
// the host; storage.cpp saves them to flash. docs/protocol.md lists the keys.

#pragma once

#include <cstdint>
#include <string>
#include <vector>

struct DeviceConfig {
  std::string wifi_ssid;
  std::string wifi_password;
  std::string ntfy_server = "https://ntfy.sh";
  std::string ntfy_topic;
  std::string ntfy_token;
  std::string device_name;
  uint32_t reading_interval_s = 3600;
  uint32_t repeat_count = 24;

  bool wifi_configured() const { return !wifi_ssid.empty(); }
  bool publishing_configured() const { return wifi_configured() && !ntfy_topic.empty(); }
};

// The keys `config <key> <value>` accepts, in the order `config` shows them.
const std::vector<std::string>& config_keys();

// Default settings for a device, with the device name derived from its ID.
DeviceConfig default_config(const std::string& device_id);

// Sets one setting from its text form. An empty value restores the default. Returns
// false and fills error_message when the key is unknown or the value is not allowed,
// leaving config unchanged.
bool set_config_value(DeviceConfig& config, const std::string& device_id, const std::string& key,
                      const std::string& value, std::string& error_message);

// The text form of a setting for display. Secrets show only as "(set)" or "(not set)".
std::string config_value_for_display(const DeviceConfig& config, const std::string& key);
