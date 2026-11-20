#include "storage.h"

#include <Preferences.h>

#include <vector>

namespace {

constexpr char preferences_namespace[] = "logger";

// NVS keys are limited to 15 characters, so some differ from the setting names.
constexpr char wifi_ssid_key[] = "wifi_ssid";
constexpr char wifi_password_key[] = "wifi_pass";
constexpr char ntfy_server_key[] = "ntfy_server";
constexpr char ntfy_topic_key[] = "ntfy_topic";
constexpr char ntfy_token_key[] = "ntfy_token";
constexpr char device_name_key[] = "device_name";
constexpr char reading_interval_key[] = "interval_s";
constexpr char repeat_count_key[] = "repeat_count";
constexpr char readings_key[] = "readings";

std::string get_string(Preferences& preferences, const char* key, const std::string& default_value) {
  if (!preferences.isKey(key)) {
    return default_value;
  }
  return preferences.getString(key).c_str();
}

}  // namespace

DeviceConfig load_config(const std::string& device_id) {
  DeviceConfig config = default_config(device_id);
  Preferences preferences;
  if (!preferences.begin(preferences_namespace, true)) {
    return config;  // Nothing saved yet.
  }
  config.wifi_ssid = get_string(preferences, wifi_ssid_key, config.wifi_ssid);
  config.wifi_password = get_string(preferences, wifi_password_key, config.wifi_password);
  config.ntfy_server = get_string(preferences, ntfy_server_key, config.ntfy_server);
  config.ntfy_topic = get_string(preferences, ntfy_topic_key, config.ntfy_topic);
  config.ntfy_token = get_string(preferences, ntfy_token_key, config.ntfy_token);
  config.device_name = get_string(preferences, device_name_key, config.device_name);
  config.reading_interval_s = preferences.getUInt(reading_interval_key, config.reading_interval_s);
  config.repeat_count = preferences.getUInt(repeat_count_key, config.repeat_count);
  preferences.end();
  return config;
}

bool save_config(const DeviceConfig& config) {
  Preferences preferences;
  if (!preferences.begin(preferences_namespace, false)) {
    return false;
  }
  bool saved = true;
  // putString returns 0 for an empty string, so check emptiness separately.
  auto put_string = [&](const char* key, const std::string& value) {
    const size_t written = preferences.putString(key, value.c_str());
    saved = saved && (value.empty() || written == value.size());
  };
  put_string(wifi_ssid_key, config.wifi_ssid);
  put_string(wifi_password_key, config.wifi_password);
  put_string(ntfy_server_key, config.ntfy_server);
  put_string(ntfy_topic_key, config.ntfy_topic);
  put_string(ntfy_token_key, config.ntfy_token);
  put_string(device_name_key, config.device_name);
  saved = preferences.putUInt(reading_interval_key, config.reading_interval_s) > 0 && saved;
  saved = preferences.putUInt(repeat_count_key, config.repeat_count) > 0 && saved;
  preferences.end();
  return saved;
}

bool load_readings(ReadingStore& reading_store) {
  Preferences preferences;
  if (!preferences.begin(preferences_namespace, true)) {
    return false;
  }
  const size_t saved_size = preferences.isKey(readings_key) ? preferences.getBytesLength(readings_key) : 0;
  std::vector<uint8_t> bytes(saved_size);
  if (saved_size > 0) {
    preferences.getBytes(readings_key, bytes.data(), saved_size);
  }
  preferences.end();
  return saved_size > 0 && reading_store.deserialize(bytes);
}

bool save_readings(const ReadingStore& reading_store) {
  const std::vector<uint8_t> bytes = reading_store.serialize();
  Preferences preferences;
  if (!preferences.begin(preferences_namespace, false)) {
    return false;
  }
  const size_t written = preferences.putBytes(readings_key, bytes.data(), bytes.size());
  preferences.end();
  return written == bytes.size();
}
