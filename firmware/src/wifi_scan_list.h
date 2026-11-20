// Tidies a WiFi scan for display: one entry per network name, strongest first.
// Plain C++ so it can be unit tested on the host.

#pragma once

#include <string>
#include <vector>

struct ScannedNetwork {
  std::string ssid;
  int rssi_dbm = 0;
  std::string security;  // for example "WPA2" or "open"
};

// Drops hidden networks (empty names), keeps the strongest access point for each name,
// and sorts by signal, strongest first (ties by name).
std::vector<ScannedNetwork> strongest_per_network(const std::vector<ScannedNetwork>& networks);

// "network <rssi> <security> <ssid>": the name goes last because it may hold spaces.
std::string format_scanned_network(const ScannedNetwork& network);
