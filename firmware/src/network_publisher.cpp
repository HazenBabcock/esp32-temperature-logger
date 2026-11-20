#include "network_publisher.h"

#include <Arduino.h>
#include <HTTPClient.h>
#include <NetworkClientSecure.h>
#include <WiFi.h>
#include <esp_sntp.h>

#include <ctime>

namespace {

// Any time before this means the clock has never been set (it starts at 1970).
constexpr time_t earliest_valid_unix_time_s = 1735689600;  // 2025-01-01 UTC
constexpr uint32_t http_timeout_ms = 15000;
constexpr size_t error_body_excerpt_length = 120;

volatile uint8_t last_disconnect_reason = 0;
bool wifi_event_handler_installed = false;

void remember_disconnect_reason(arduino_event_id_t event, arduino_event_info_t info) {
  if (event == ARDUINO_EVENT_WIFI_STA_DISCONNECTED) {
    last_disconnect_reason = info.wifi_sta_disconnected.reason;
  }
}

std::string describe_wifi_failure(wl_status_t status) {
  const uint8_t reason = last_disconnect_reason;
  if (status == WL_NO_SSID_AVAIL || reason == WIFI_REASON_NO_AP_FOUND) {
    return "network not found";
  }
  switch (reason) {
    case WIFI_REASON_AUTH_FAIL:
    case WIFI_REASON_4WAY_HANDSHAKE_TIMEOUT:
    case WIFI_REASON_HANDSHAKE_TIMEOUT:
      return std::string("wrong password? (") + WiFi.disconnectReasonName(static_cast<wifi_err_reason_t>(reason)) + ")";
    case 0:
      return "timed out";
    default:
      return WiFi.disconnectReasonName(static_cast<wifi_err_reason_t>(reason));
  }
}

}  // namespace

bool clock_is_set() { return time(nullptr) >= earliest_valid_unix_time_s; }

bool connect_wifi(const DeviceConfig& config, uint32_t timeout_ms, std::string& error_message) {
  if (!wifi_event_handler_installed) {
    WiFi.onEvent(remember_disconnect_reason);
    wifi_event_handler_installed = true;
  }
  last_disconnect_reason = 0;
  WiFi.mode(WIFI_STA);
  WiFi.setAutoReconnect(false);
  WiFi.begin(config.wifi_ssid.c_str(), config.wifi_password.c_str());
  const uint32_t start_ms = millis();
  while (WiFi.status() != WL_CONNECTED) {
    if (millis() - start_ms >= timeout_ms) {
      error_message = describe_wifi_failure(WiFi.status());
      return false;
    }
    delay(100);
  }
  return true;
}

bool sync_clock(uint32_t timeout_ms) {
  sntp_set_sync_status(SNTP_SYNC_STATUS_RESET);
  configTime(0, 0, "pool.ntp.org", "time.google.com");
  const uint32_t start_ms = millis();
  while (sntp_get_sync_status() != SNTP_SYNC_STATUS_COMPLETED) {
    if (millis() - start_ms >= timeout_ms) {
      return false;
    }
    delay(100);
  }
  return clock_is_set();
}

int post_message(const DeviceConfig& config, const std::string& body, const std::string& title,
                 std::string& error_message) {
  const std::string url = config.ntfy_server + "/" + config.ntfy_topic;
  const bool use_tls = config.ntfy_server.rfind("https://", 0) == 0;
  NetworkClientSecure secure_client;
  NetworkClient plain_client;
  HTTPClient http;
  http.setTimeout(http_timeout_ms);
  http.setConnectTimeout(http_timeout_ms);
  bool began;
  if (use_tls) {
    secure_client.useBuiltinCACertBundle();
    began = http.begin(secure_client, url.c_str());
  } else {
    began = http.begin(plain_client, url.c_str());
  }
  if (!began) {
    error_message = "could not parse the server URL";
    return -1;
  }
  http.addHeader("X-Priority", "1");
  if (!title.empty()) {
    http.addHeader("X-Title", title.c_str());
  }
  if (!config.ntfy_token.empty()) {
    http.addHeader("Authorization", ("Bearer " + config.ntfy_token).c_str());
  }
  const int status = http.POST(reinterpret_cast<uint8_t*>(const_cast<char*>(body.data())), body.size());
  if (status < 0) {
    error_message = HTTPClient::errorToString(status).c_str();
  } else if (status != 200) {
    std::string response_body = http.getString().c_str();
    if (response_body.size() > error_body_excerpt_length) {
      response_body.resize(error_body_excerpt_length);
    }
    while (!response_body.empty() && (response_body.back() == '\n' || response_body.back() == '\r')) {
      response_body.pop_back();
    }
    error_message = "HTTP " + std::to_string(status) + ": " + response_body;
  }
  http.end();
  return status;
}

void turn_wifi_off() {
  esp_sntp_stop();
  WiFi.disconnect(true);
  WiFi.mode(WIFI_OFF);
}
