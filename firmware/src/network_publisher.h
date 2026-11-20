// Joins WiFi, sets the clock by NTP and posts messages to ntfy.

#pragma once

#include <cstdint>
#include <string>

#include "device_config.h"
#include "wifi_scan_list.h"

bool clock_is_set();

// Scans for WiFi networks (2.4 GHz only: the ESP32-S3 has no 5 GHz radio), then turns
// WiFi off again. Blocks for a few seconds. One entry per access point, unsorted.
std::vector<ScannedNetwork> scan_wifi_networks();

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
