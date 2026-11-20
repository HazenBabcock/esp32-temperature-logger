// Joins WiFi, sets the clock by NTP and posts messages to ntfy.

#pragma once

#include <cstdint>
#include <string>

#include "device_config.h"

bool clock_is_set();

// Blocks for up to timeout_ms. On failure, error_message says why, for example
// "network not found" or "wrong password?".
bool connect_wifi(const DeviceConfig& config, uint32_t timeout_ms, std::string& error_message);

// Blocks for up to timeout_ms waiting for an NTP answer. Needs WiFi.
bool sync_clock(uint32_t timeout_ms);

// Returns the HTTP status, or a negative HTTPClient error. Anything but 200 fills
// error_message.
int post_message(const DeviceConfig& config, const std::string& body, const std::string& title,
                 std::string& error_message);

void turn_wifi_off();
