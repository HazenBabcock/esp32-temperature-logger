// The Bluetooth setup service: the USB serial commands, carried over Bluetooth LE.
//
// A client writes command text to the command characteristic and gets the replies as
// indications on the reply characteristic, both split into pieces that fit the link's
// MTU. Both characteristics need an encrypted link: "Just Works" pairing with LE Secure
// Connections and bonding, since the device has no screen or keypad. One client at a
// time. docs/protocol.md describes the protocol.

#pragma once

#include <cstdint>
#include <string>

namespace ble_setup {

constexpr char service_uuid[] = "8788dac3-3ba1-49ad-8660-e74066c41361";
constexpr char command_characteristic_uuid[] = "b29be453-729e-4d29-be2c-31f255ad3687";
constexpr char reply_characteristic_uuid[] = "b59034c3-4b5e-4b4a-9274-e3b213760ca9";

enum class EventType { connected, disconnected, paired, pairing_failed };

struct Event {
  EventType type = EventType::connected;
  char peer_address[18] = {};
  int status = 0;  // the NimBLE error code, for pairing_failed
};

// Starts the Bluetooth stack and the service. Doesn't advertise yet.
void begin(const std::string& device_name);

// Takes effect at once, restarting advertising if it was running.
void set_device_name(const std::string& device_name);

// Advertises while wanted and no client is connected; stops otherwise. Call often.
void update_advertising(bool wanted);

bool client_connected();
void disconnect_client();

// Connection and pairing events, queued by the Bluetooth task for loop() to report.
bool next_event(Event& event);

// The bytes the client has written since the last call.
std::string take_received_bytes();

// Sends text to the connected client, as many indications as it takes.
void send_text(const std::string& text);

}  // namespace ble_setup
