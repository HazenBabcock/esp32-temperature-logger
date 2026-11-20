#include "reading_store.h"

#include <algorithm>
#include <cstring>

namespace {

constexpr uint8_t serialized_format_version = 1;
// unix_time_s (4) + three floats (12) + sent flag (1)
constexpr size_t serialized_reading_size = 17;
constexpr size_t serialized_header_size = 3;  // version (1) + reading count (2)

template <typename Value>
void append_bytes(std::vector<uint8_t>& bytes, const Value& value) {
  uint8_t value_bytes[sizeof(Value)];
  std::memcpy(value_bytes, &value, sizeof(Value));
  bytes.insert(bytes.end(), value_bytes, value_bytes + sizeof(Value));
}

template <typename Value>
Value read_bytes(const uint8_t* source) {
  Value value;
  std::memcpy(&value, source, sizeof(Value));
  return value;
}

}  // namespace

ReadingStore::ReadingStore(size_t capacity) : capacity_(capacity) {}

void ReadingStore::add(const StoredReading& reading) {
  if (capacity_ == 0) {
    ++dropped_count_;
    return;
  }
  if (readings_.size() >= capacity_) {
    readings_.erase(readings_.begin());
    ++dropped_count_;
  }
  readings_.push_back(reading);
}

size_t ReadingStore::assign_times(uint32_t now_unix_time_s, uint32_t now_uptime_s) {
  size_t assigned_count = 0;
  for (StoredReading& reading : readings_) {
    if (reading.unix_time_s != 0 || reading.uptime_s > now_uptime_s) {
      continue;
    }
    const uint32_t age_s = now_uptime_s - reading.uptime_s;
    if (age_s >= now_unix_time_s) {
      continue;
    }
    reading.unix_time_s = now_unix_time_s - age_s;
    ++assigned_count;
  }
  return assigned_count;
}

std::vector<size_t> ReadingStore::select_for_message(size_t repeat_count, size_t max_readings) const {
  std::vector<size_t> unsent_indices;
  for (size_t index = 0; index < readings_.size() && unsent_indices.size() < max_readings; ++index) {
    if (!readings_[index].sent && readings_[index].unix_time_s != 0) {
      unsent_indices.push_back(index);
    }
  }
  if (unsent_indices.empty()) {
    return {};
  }

  // Repeats are the newest sent readings older than the first unsent one, limited so
  // that at least one unsent reading always fits.
  const size_t repeat_limit = std::min(repeat_count, max_readings > 0 ? max_readings - 1 : 0);
  std::vector<size_t> repeat_indices;
  for (size_t index = unsent_indices.front(); index > 0 && repeat_indices.size() < repeat_limit; --index) {
    if (readings_[index - 1].sent) {
      repeat_indices.push_back(index - 1);
    }
  }

  std::vector<size_t> selected(repeat_indices.rbegin(), repeat_indices.rend());
  const size_t room_for_unsent = max_readings - selected.size();
  for (size_t position = 0; position < unsent_indices.size() && position < room_for_unsent; ++position) {
    selected.push_back(unsent_indices[position]);
  }
  return selected;
}

void ReadingStore::mark_sent(const std::vector<size_t>& indices, size_t repeat_count) {
  for (const size_t index : indices) {
    if (index < readings_.size()) {
      readings_[index].sent = true;
    }
  }
  // Keep every unsent reading and the newest repeat_count sent ones.
  size_t sent_to_keep = repeat_count;
  std::vector<StoredReading> kept;
  kept.reserve(readings_.size());
  for (size_t index = readings_.size(); index > 0; --index) {
    const StoredReading& reading = readings_[index - 1];
    if (!reading.sent) {
      kept.push_back(reading);
    } else if (sent_to_keep > 0) {
      kept.push_back(reading);
      --sent_to_keep;
    }
  }
  readings_.assign(kept.rbegin(), kept.rend());
}

size_t ReadingStore::unsent_count() const {
  size_t count = 0;
  for (const StoredReading& reading : readings_) {
    if (!reading.sent) {
      ++count;
    }
  }
  return count;
}

std::vector<uint8_t> ReadingStore::serialize() const {
  std::vector<uint8_t> bytes;
  uint16_t timestamped_count = 0;
  for (const StoredReading& reading : readings_) {
    if (reading.unix_time_s != 0) {
      ++timestamped_count;
    }
  }
  bytes.reserve(serialized_header_size + timestamped_count * serialized_reading_size);
  bytes.push_back(serialized_format_version);
  append_bytes(bytes, timestamped_count);
  for (const StoredReading& reading : readings_) {
    if (reading.unix_time_s == 0) {
      continue;
    }
    append_bytes(bytes, reading.unix_time_s);
    append_bytes(bytes, reading.temperature_c);
    append_bytes(bytes, reading.relative_humidity_percent);
    append_bytes(bytes, reading.pressure_hpa);
    bytes.push_back(reading.sent ? 1 : 0);
  }
  return bytes;
}

bool ReadingStore::deserialize(const std::vector<uint8_t>& bytes) {
  readings_.clear();
  if (bytes.size() < serialized_header_size || bytes[0] != serialized_format_version) {
    return false;
  }
  const uint16_t reading_count = read_bytes<uint16_t>(&bytes[1]);
  if (bytes.size() != serialized_header_size + reading_count * serialized_reading_size) {
    return false;
  }
  const uint8_t* source = &bytes[serialized_header_size];
  for (uint16_t reading_number = 0; reading_number < reading_count; ++reading_number) {
    StoredReading reading;
    reading.unix_time_s = read_bytes<uint32_t>(source);
    reading.temperature_c = read_bytes<float>(source + 4);
    reading.relative_humidity_percent = read_bytes<float>(source + 8);
    reading.pressure_hpa = read_bytes<float>(source + 12);
    reading.sent = source[16] != 0;
    reading.uptime_s = 0;
    source += serialized_reading_size;
    add(reading);
  }
  return true;
}
