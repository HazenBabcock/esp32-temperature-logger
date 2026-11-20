// Saves the settings and the reading store in the ESP32's NVS flash.

#pragma once

#include <string>

#include "device_config.h"
#include "reading_store.h"

DeviceConfig load_config(const std::string& device_id);
bool save_config(const DeviceConfig& config);

// Returns false when nothing was saved yet or the saved data was unreadable.
bool load_readings(ReadingStore& reading_store);
bool save_readings(const ReadingStore& reading_store);
