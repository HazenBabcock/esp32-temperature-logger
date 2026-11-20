#include "wifi_scan_list.h"

#include <algorithm>
#include <map>

std::vector<ScannedNetwork> strongest_per_network(const std::vector<ScannedNetwork>& networks) {
  std::map<std::string, ScannedNetwork> strongest_by_name;
  for (const ScannedNetwork& network : networks) {
    if (network.ssid.empty()) {
      continue;
    }
    const auto existing = strongest_by_name.find(network.ssid);
    if (existing == strongest_by_name.end() || network.rssi_dbm > existing->second.rssi_dbm) {
      strongest_by_name[network.ssid] = network;
    }
  }
  std::vector<ScannedNetwork> result;
  for (const auto& entry : strongest_by_name) {
    result.push_back(entry.second);
  }
  std::stable_sort(result.begin(), result.end(), [](const ScannedNetwork& first, const ScannedNetwork& second) {
    return first.rssi_dbm > second.rssi_dbm;
  });
  return result;
}

std::string format_scanned_network(const ScannedNetwork& network) {
  return "network " + std::to_string(network.rssi_dbm) + " " + network.security + " " + network.ssid;
}
