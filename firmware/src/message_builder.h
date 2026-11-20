// Builds the JSON body of an ntfy message (docs/protocol.md). Plain C++ so it can be
// unit tested on the host.

#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

#include "reading_store.h"

constexpr char message_format[] = "esp32-temperature-logger/1";
// Keeps a message under ntfy's 4096-byte limit even with a 32-byte name that needs
// escaping throughout and every value at its widest.
constexpr size_t max_readings_per_message = 80;
constexpr size_t ntfy_message_size_limit = 4096;

struct MessageIdentity {
  std::string device_id;
  std::string device_name;
  std::string firmware_version;
  uint32_t interval_s = 0;
};

std::string json_escape(const std::string& text);

std::string build_message(const MessageIdentity& identity, const std::vector<StoredReading>& readings);

// The device name as an X-Title header value, or empty when it isn't printable ASCII.
std::string title_header_value(const std::string& device_name);
