#include <unity.h>

#include <vector>

#include "wifi_scan_list.h"

void setUp() {}
void tearDown() {}

void test_strongest_access_point_per_name_sorted_by_signal() {
  const std::vector<ScannedNetwork> scanned = {
      {"Home", -70, "WPA2"},  {"", -40, "WPA2"},         {"Neighbour", -60, "WPA3"},
      {"Home", -48, "WPA2"},  {"Cafe guest", -60, "open"}, {"Home", -90, "WPA2"},
  };
  const std::vector<ScannedNetwork> tidy = strongest_per_network(scanned);
  TEST_ASSERT_EQUAL_size_t(3, tidy.size());
  TEST_ASSERT_EQUAL_STRING("Home", tidy[0].ssid.c_str());
  TEST_ASSERT_EQUAL_INT(-48, tidy[0].rssi_dbm);
  // Equal signals keep name order.
  TEST_ASSERT_EQUAL_STRING("Cafe guest", tidy[1].ssid.c_str());
  TEST_ASSERT_EQUAL_STRING("Neighbour", tidy[2].ssid.c_str());
}

void test_format_puts_the_name_last() {
  TEST_ASSERT_EQUAL_STRING("network -60 open Cafe guest", format_scanned_network({"Cafe guest", -60, "open"}).c_str());
}

void test_empty_scan() { TEST_ASSERT_EQUAL_size_t(0, strongest_per_network({}).size()); }

int main() {
  UNITY_BEGIN();
  RUN_TEST(test_strongest_access_point_per_name_sorted_by_signal);
  RUN_TEST(test_format_puts_the_name_last);
  RUN_TEST(test_empty_scan);
  return UNITY_END();
}
