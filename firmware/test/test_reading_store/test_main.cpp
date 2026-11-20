#include <unity.h>

#include <vector>

#include "reading_store.h"

namespace {

constexpr uint32_t base_unix_time_s = 1763600400;  // 2025-11-20T01:00:00Z, on the hour

StoredReading timestamped_reading(uint32_t hour, bool sent = false) {
  StoredReading reading;
  reading.unix_time_s = base_unix_time_s + hour * 3600;
  reading.uptime_s = hour * 3600;
  reading.temperature_c = 20.0f + hour * 0.01f;
  reading.relative_humidity_percent = 50.0f;
  reading.pressure_hpa = 1013.25f;
  reading.sent = sent;
  return reading;
}

StoredReading untimestamped_reading(uint32_t uptime_s) {
  StoredReading reading;
  reading.uptime_s = uptime_s;
  reading.temperature_c = 21.0f;
  return reading;
}

void assert_indices(const std::vector<size_t>& expected, const std::vector<size_t>& actual) {
  TEST_ASSERT_EQUAL_size_t(expected.size(), actual.size());
  for (size_t position = 0; position < expected.size(); ++position) {
    TEST_ASSERT_EQUAL_size_t(expected[position], actual[position]);
  }
}

// Publishes everything waiting, the way the firmware's publish cycle does.
size_t publish_all(ReadingStore& store, size_t repeat_count, size_t max_readings,
                   std::vector<std::vector<StoredReading>>& messages) {
  size_t message_count = 0;
  while (true) {
    const std::vector<size_t> indices = store.select_for_message(repeat_count, max_readings);
    if (indices.empty()) {
      return message_count;
    }
    std::vector<StoredReading> message;
    for (const size_t index : indices) {
      message.push_back(store.at(index));
    }
    messages.push_back(message);
    store.mark_sent(indices, repeat_count);
    ++message_count;
  }
}

}  // namespace

void setUp() {}
void tearDown() {}

void test_full_store_drops_the_oldest_reading() {
  ReadingStore store(3);
  for (uint32_t hour = 0; hour < 5; ++hour) {
    store.add(timestamped_reading(hour));
  }
  TEST_ASSERT_EQUAL_size_t(3, store.size());
  TEST_ASSERT_EQUAL_size_t(2, store.dropped_count());
  TEST_ASSERT_EQUAL_UINT32(timestamped_reading(2).unix_time_s, store.at(0).unix_time_s);
}

void test_assign_times_works_back_from_uptime() {
  ReadingStore store;
  store.add(timestamped_reading(0));
  store.add(untimestamped_reading(100));
  store.add(untimestamped_reading(160));
  const size_t assigned = store.assign_times(base_unix_time_s + 1000, 200);
  TEST_ASSERT_EQUAL_size_t(2, assigned);
  TEST_ASSERT_EQUAL_UINT32(base_unix_time_s, store.at(0).unix_time_s);
  TEST_ASSERT_EQUAL_UINT32(base_unix_time_s + 900, store.at(1).unix_time_s);
  TEST_ASSERT_EQUAL_UINT32(base_unix_time_s + 960, store.at(2).unix_time_s);
}

void test_nothing_to_select_when_everything_is_sent() {
  ReadingStore store;
  store.add(timestamped_reading(0, true));
  store.add(timestamped_reading(1, true));
  TEST_ASSERT_TRUE(store.select_for_message(24, 80).empty());
}

void test_selection_repeats_recent_sent_readings_before_unsent_ones() {
  ReadingStore store;
  for (uint32_t hour = 0; hour < 3; ++hour) {
    store.add(timestamped_reading(hour, true));
  }
  store.add(timestamped_reading(3));
  store.add(timestamped_reading(4));
  assert_indices({1, 2, 3, 4}, store.select_for_message(2, 80));
}

void test_selection_skips_unsent_readings_without_a_timestamp() {
  ReadingStore store;
  store.add(timestamped_reading(0, true));
  store.add(timestamped_reading(1));
  store.add(untimestamped_reading(7300));
  assert_indices({0, 1}, store.select_for_message(24, 80));
}

void test_selection_takes_the_oldest_unsent_readings_up_to_the_limit() {
  ReadingStore store;
  for (uint32_t hour = 0; hour < 3; ++hour) {
    store.add(timestamped_reading(hour, true));
  }
  for (uint32_t hour = 3; hour < 13; ++hour) {
    store.add(timestamped_reading(hour));
  }
  assert_indices({1, 2, 3, 4, 5}, store.select_for_message(2, 5));
}

void test_repeats_always_leave_room_for_one_unsent_reading() {
  ReadingStore store;
  store.add(timestamped_reading(0, true));
  store.add(timestamped_reading(1, true));
  store.add(timestamped_reading(2));
  assert_indices({2}, store.select_for_message(24, 1));
}

void test_mark_sent_keeps_unsent_and_the_newest_repeat_count_sent() {
  ReadingStore store;
  for (uint32_t hour = 0; hour < 6; ++hour) {
    store.add(timestamped_reading(hour));
  }
  store.add(untimestamped_reading(99999));
  store.mark_sent({0, 1, 2, 3, 4, 5}, 2);
  TEST_ASSERT_EQUAL_size_t(3, store.size());
  TEST_ASSERT_EQUAL_UINT32(timestamped_reading(4).unix_time_s, store.at(0).unix_time_s);
  TEST_ASSERT_EQUAL_UINT32(timestamped_reading(5).unix_time_s, store.at(1).unix_time_s);
  TEST_ASSERT_EQUAL_UINT32(0, store.at(2).unix_time_s);
  TEST_ASSERT_EQUAL_size_t(1, store.unsent_count());
}

void test_outage_backlog_goes_out_after_the_repeats() {
  ReadingStore store;
  std::vector<std::vector<StoredReading>> messages;
  for (uint32_t hour = 0; hour < 5; ++hour) {
    store.add(timestamped_reading(hour));
    publish_all(store, 3, 80, messages);
  }
  // WiFi down for ten readings, then back.
  for (uint32_t hour = 5; hour < 15; ++hour) {
    store.add(timestamped_reading(hour));
  }
  messages.clear();
  TEST_ASSERT_EQUAL_size_t(1, publish_all(store, 3, 80, messages));
  TEST_ASSERT_EQUAL_size_t(13, messages[0].size());
  TEST_ASSERT_EQUAL_UINT32(timestamped_reading(2).unix_time_s, messages[0].front().unix_time_s);
  TEST_ASSERT_EQUAL_UINT32(timestamped_reading(14).unix_time_s, messages[0].back().unix_time_s);
  TEST_ASSERT_EQUAL_size_t(0, store.unsent_count());
  TEST_ASSERT_EQUAL_size_t(3, store.size());
}

void test_long_backlog_splits_into_messages_that_overlap_by_the_repeats() {
  ReadingStore store;
  for (uint32_t hour = 0; hour < 100; ++hour) {
    store.add(timestamped_reading(hour));
  }
  std::vector<std::vector<StoredReading>> messages;
  TEST_ASSERT_EQUAL_size_t(2, publish_all(store, 24, 80, messages));
  TEST_ASSERT_EQUAL_size_t(80, messages[0].size());
  TEST_ASSERT_EQUAL_UINT32(timestamped_reading(0).unix_time_s, messages[0].front().unix_time_s);
  // The second message repeats the last 24 of the first, then the remaining 20.
  TEST_ASSERT_EQUAL_size_t(44, messages[1].size());
  TEST_ASSERT_EQUAL_UINT32(timestamped_reading(56).unix_time_s, messages[1].front().unix_time_s);
  TEST_ASSERT_EQUAL_UINT32(timestamped_reading(99).unix_time_s, messages[1].back().unix_time_s);
}

void test_serialize_round_trip_keeps_only_timestamped_readings() {
  ReadingStore store;
  store.add(timestamped_reading(0, true));
  store.add(timestamped_reading(1));
  store.add(untimestamped_reading(5000));
  ReadingStore restored;
  TEST_ASSERT_TRUE(restored.deserialize(store.serialize()));
  TEST_ASSERT_EQUAL_size_t(2, restored.size());
  TEST_ASSERT_EQUAL_UINT32(store.at(0).unix_time_s, restored.at(0).unix_time_s);
  TEST_ASSERT_TRUE(restored.at(0).sent);
  TEST_ASSERT_FALSE(restored.at(1).sent);
  TEST_ASSERT_EQUAL_FLOAT(store.at(1).temperature_c, restored.at(1).temperature_c);
  TEST_ASSERT_EQUAL_FLOAT(store.at(1).pressure_hpa, restored.at(1).pressure_hpa);
}

void test_deserialize_rejects_bad_data() {
  ReadingStore store;
  store.add(timestamped_reading(0));
  std::vector<uint8_t> bytes = store.serialize();
  bytes.pop_back();
  ReadingStore restored;
  TEST_ASSERT_FALSE(restored.deserialize(bytes));
  TEST_ASSERT_EQUAL_size_t(0, restored.size());
  TEST_ASSERT_FALSE(restored.deserialize({}));
  TEST_ASSERT_FALSE(restored.deserialize({9, 0, 0}));
}

int main() {
  UNITY_BEGIN();
  RUN_TEST(test_full_store_drops_the_oldest_reading);
  RUN_TEST(test_assign_times_works_back_from_uptime);
  RUN_TEST(test_nothing_to_select_when_everything_is_sent);
  RUN_TEST(test_selection_repeats_recent_sent_readings_before_unsent_ones);
  RUN_TEST(test_selection_skips_unsent_readings_without_a_timestamp);
  RUN_TEST(test_selection_takes_the_oldest_unsent_readings_up_to_the_limit);
  RUN_TEST(test_repeats_always_leave_room_for_one_unsent_reading);
  RUN_TEST(test_mark_sent_keeps_unsent_and_the_newest_repeat_count_sent);
  RUN_TEST(test_outage_backlog_goes_out_after_the_repeats);
  RUN_TEST(test_long_backlog_splits_into_messages_that_overlap_by_the_repeats);
  RUN_TEST(test_serialize_round_trip_keeps_only_timestamped_readings);
  RUN_TEST(test_deserialize_rejects_bad_data);
  return UNITY_END();
}
