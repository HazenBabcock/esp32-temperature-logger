#include <unity.h>

#include <string>

#include "device_config.h"

namespace {

const std::string device_id = "98c3776161a0";

// Returns the error message, or "" when the value was accepted.
std::string try_to_set(DeviceConfig& config, const std::string& key, const std::string& value) {
  std::string error_message;
  if (set_config_value(config, device_id, key, value, error_message)) {
    return "";
  }
  TEST_ASSERT_FALSE(error_message.empty());
  return error_message;
}

}  // namespace

void setUp() {}
void tearDown() {}

void test_defaults() {
  const DeviceConfig config = default_config(device_id);
  TEST_ASSERT_EQUAL_STRING("esp32-61a0", config.device_name.c_str());
  TEST_ASSERT_EQUAL_STRING("https://ntfy.sh", config.ntfy_server.c_str());
  TEST_ASSERT_EQUAL_UINT32(3600, config.reading_interval_s);
  TEST_ASSERT_EQUAL_UINT32(24, config.repeat_count);
  TEST_ASSERT_FALSE(config.wifi_configured());
  TEST_ASSERT_FALSE(config.publishing_configured());
}

void test_publishing_needs_both_wifi_and_a_topic() {
  DeviceConfig config = default_config(device_id);
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "wifi_ssid", "Home network").c_str());
  TEST_ASSERT_TRUE(config.wifi_configured());
  TEST_ASSERT_FALSE(config.publishing_configured());
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "ntfy_topic", "esp32tl-0a1b2c3d").c_str());
  TEST_ASSERT_TRUE(config.publishing_configured());
}

void test_reading_interval_must_divide_a_day() {
  DeviceConfig config = default_config(device_id);
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "reading_interval_s", "60").c_str());
  TEST_ASSERT_EQUAL_UINT32(60, config.reading_interval_s);
  for (const char* rejected : {"59", "7000", "86401", "0", "abc", "-60", "60 s", "99999999999"}) {
    TEST_ASSERT_NOT_EQUAL(0, try_to_set(config, "reading_interval_s", rejected).size());
    TEST_ASSERT_EQUAL_UINT32(60, config.reading_interval_s);
  }
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "reading_interval_s", "").c_str());
  TEST_ASSERT_EQUAL_UINT32(3600, config.reading_interval_s);
}

void test_repeat_count_range() {
  DeviceConfig config = default_config(device_id);
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "repeat_count", "0").c_str());
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "repeat_count", "48").c_str());
  TEST_ASSERT_NOT_EQUAL(0, try_to_set(config, "repeat_count", "49").size());
  TEST_ASSERT_EQUAL_UINT32(48, config.repeat_count);
}

void test_topic_characters() {
  DeviceConfig config = default_config(device_id);
  TEST_ASSERT_NOT_EQUAL(0, try_to_set(config, "ntfy_topic", "has space").size());
  TEST_ASSERT_NOT_EQUAL(0, try_to_set(config, "ntfy_topic", "slash/topic").size());
  TEST_ASSERT_NOT_EQUAL(0, try_to_set(config, "ntfy_topic", std::string(65, 'a')).size());
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "ntfy_topic", "Ok_topic-1").c_str());
}

void test_server_must_be_a_bare_http_or_https_url() {
  DeviceConfig config = default_config(device_id);
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "ntfy_server", "http://192.168.1.83:8080").c_str());
  for (const char* rejected : {"ntfy.sh", "https://", "https://ntfy.sh/", "https://ntfy.sh/topic", "ftp://x"}) {
    TEST_ASSERT_NOT_EQUAL(0, try_to_set(config, "ntfy_server", rejected).size());
  }
  TEST_ASSERT_EQUAL_STRING("http://192.168.1.83:8080", config.ntfy_server.c_str());
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "ntfy_server", "").c_str());
  TEST_ASSERT_EQUAL_STRING("https://ntfy.sh", config.ntfy_server.c_str());
}

void test_device_name_allows_utf8_but_not_control_characters() {
  DeviceConfig config = default_config(device_id);
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "device_name", "Caf\xc3\xa9 shelf").c_str());
  TEST_ASSERT_NOT_EQUAL(0, try_to_set(config, "device_name", "tab\there").size());
  TEST_ASSERT_NOT_EQUAL(0, try_to_set(config, "device_name", std::string(33, 'x')).size());
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "device_name", "").c_str());
  TEST_ASSERT_EQUAL_STRING("esp32-61a0", config.device_name.c_str());
}

void test_secrets_are_never_displayed() {
  DeviceConfig config = default_config(device_id);
  TEST_ASSERT_EQUAL_STRING("(not set)", config_value_for_display(config, "wifi_password").c_str());
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "wifi_password", "correct horse battery").c_str());
  TEST_ASSERT_EQUAL_STRING("", try_to_set(config, "ntfy_token", "tk_secret").c_str());
  TEST_ASSERT_EQUAL_STRING("correct horse battery", config.wifi_password.c_str());
  TEST_ASSERT_EQUAL_STRING("(set)", config_value_for_display(config, "wifi_password").c_str());
  TEST_ASSERT_EQUAL_STRING("(set)", config_value_for_display(config, "ntfy_token").c_str());
}

void test_unknown_key_is_rejected() {
  DeviceConfig config = default_config(device_id);
  TEST_ASSERT_EQUAL_STRING("unknown setting colour", try_to_set(config, "colour", "blue").c_str());
}

int main() {
  UNITY_BEGIN();
  RUN_TEST(test_defaults);
  RUN_TEST(test_publishing_needs_both_wifi_and_a_topic);
  RUN_TEST(test_reading_interval_must_divide_a_day);
  RUN_TEST(test_repeat_count_range);
  RUN_TEST(test_topic_characters);
  RUN_TEST(test_server_must_be_a_bare_http_or_https_url);
  RUN_TEST(test_device_name_allows_utf8_but_not_control_characters);
  RUN_TEST(test_secrets_are_never_displayed);
  RUN_TEST(test_unknown_key_is_rejected);
  return UNITY_END();
}
