#include <unity.h>

#include <cmath>
#include <string>
#include <vector>

#include "message_builder.h"

namespace {

MessageIdentity example_identity() {
  MessageIdentity identity;
  identity.device_id = "00005e005342";
  identity.device_name = "Living room";
  identity.firmware_version = "2026.11.19.2";
  identity.interval_s = 3600;
  return identity;
}

StoredReading make_reading(uint32_t unix_time_s, float temperature_c, float relative_humidity_percent,
                           float pressure_hpa) {
  StoredReading reading;
  reading.unix_time_s = unix_time_s;
  reading.temperature_c = temperature_c;
  reading.relative_humidity_percent = relative_humidity_percent;
  reading.pressure_hpa = pressure_hpa;
  return reading;
}

}  // namespace

void setUp() {}
void tearDown() {}

void test_message_matches_the_protocol_document() {
  const std::string message = build_message(
      example_identity(), {make_reading(1763600400, 20.58f, 52.61f, 1018.80f),
                           make_reading(1763604000, -3.5f, 100.0f, 990.0f)});
  TEST_ASSERT_EQUAL_STRING(
      "{\"format\":\"esp32-temperature-logger/1\",\"device_id\":\"00005e005342\","
      "\"device_name\":\"Living room\",\"firmware\":\"2026.11.19.2\",\"interval_s\":3600,"
      "\"columns\":[\"unix_time_s\",\"temperature_c\",\"relative_humidity_percent\",\"pressure_hpa\"],"
      "\"readings\":[[1763600400,20.58,52.61,1018.80],[1763604000,-3.50,100.00,990.00]]}",
      message.c_str());
}

void test_message_with_no_readings_has_an_empty_list() {
  const std::string message = build_message(example_identity(), {});
  TEST_ASSERT_TRUE(message.find("\"readings\":[]}") != std::string::npos);
}

void test_json_escape_handles_quotes_backslashes_and_control_characters() {
  TEST_ASSERT_EQUAL_STRING("say \\\"hi\\\" \\\\ \\u0009tab", json_escape("say \"hi\" \\ \ttab").c_str());
  TEST_ASSERT_EQUAL_STRING("caf\xc3\xa9", json_escape("caf\xc3\xa9").c_str());
}

void test_non_finite_values_become_null() {
  const std::string message = build_message(example_identity(), {make_reading(1, NAN, INFINITY, 1000.0f)});
  TEST_ASSERT_TRUE(message.find("[1,null,null,1000.00]") != std::string::npos);
}

void test_worst_case_message_stays_under_the_ntfy_limit() {
  MessageIdentity identity = example_identity();
  identity.device_name = std::string(32, '\x01');  // each escapes to six bytes
  identity.interval_s = 86400;
  std::vector<StoredReading> readings;
  for (size_t index = 0; index < max_readings_per_message; ++index) {
    readings.push_back(make_reading(4294967295u, -99999.99f, -99999.99f, -99999.99f));
  }
  const std::string message = build_message(identity, readings);
  TEST_ASSERT_LESS_THAN_size_t(ntfy_message_size_limit, message.size());
}

void test_title_is_only_used_for_printable_ascii_names() {
  TEST_ASSERT_EQUAL_STRING("Living room", title_header_value("Living room").c_str());
  TEST_ASSERT_EQUAL_STRING("", title_header_value("caf\xc3\xa9").c_str());
  TEST_ASSERT_EQUAL_STRING("", title_header_value("line\nbreak").c_str());
}

int main() {
  UNITY_BEGIN();
  RUN_TEST(test_message_matches_the_protocol_document);
  RUN_TEST(test_message_with_no_readings_has_an_empty_list);
  RUN_TEST(test_json_escape_handles_quotes_backslashes_and_control_characters);
  RUN_TEST(test_non_finite_values_become_null);
  RUN_TEST(test_worst_case_message_stays_under_the_ntfy_limit);
  RUN_TEST(test_title_is_only_used_for_printable_ascii_names);
  return UNITY_END();
}
