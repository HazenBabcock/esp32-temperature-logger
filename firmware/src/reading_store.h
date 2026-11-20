// The readings waiting to be published, plus the recent ones repeated in each message.
// Plain C++ so it can be unit tested on the host. docs/protocol.md describes the rules.

#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

struct StoredReading {
  uint32_t unix_time_s = 0;  // 0 until the clock has been set
  uint32_t uptime_s = 0;     // when it was taken, to timestamp it once the clock is set
  float temperature_c = 0;
  float relative_humidity_percent = 0;
  float pressure_hpa = 0;
  bool sent = false;
};

class ReadingStore {
 public:
  static constexpr size_t default_capacity = 192;

  explicit ReadingStore(size_t capacity = default_capacity);

  // Adds a reading, newest last. When full, drops the oldest reading and counts it.
  void add(const StoredReading& reading);

  // Timestamps readings taken before the clock was set, working back from uptime.
  // Returns how many readings got a timestamp.
  size_t assign_times(uint32_t now_unix_time_s, uint32_t now_uptime_s);

  // Indices of the readings for the next message, oldest first: up to repeat_count
  // already-sent readings, then the oldest timestamped unsent readings, at most
  // max_readings in all. Empty when nothing timestamped is waiting to be sent.
  std::vector<size_t> select_for_message(size_t repeat_count, size_t max_readings) const;

  // Marks readings as sent, then drops sent readings beyond the newest repeat_count.
  void mark_sent(const std::vector<size_t>& indices, size_t repeat_count);

  size_t size() const { return readings_.size(); }
  size_t unsent_count() const;
  size_t dropped_count() const { return dropped_count_; }
  const StoredReading& at(size_t index) const { return readings_[index]; }
  const std::vector<StoredReading>& readings() const { return readings_; }

  // Saving to flash keeps only timestamped readings: an untimestamped reading from
  // before a power cut could never get a timestamp.
  std::vector<uint8_t> serialize() const;
  // Replaces the contents. Returns false (and leaves the store empty) on bad data.
  bool deserialize(const std::vector<uint8_t>& bytes);

 private:
  size_t capacity_;
  size_t dropped_count_ = 0;
  std::vector<StoredReading> readings_;
};
