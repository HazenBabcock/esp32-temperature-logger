#include "ble_setup.h"

#include <BLEDevice.h>
#include <BLESecurity.h>
#include <BLEServer.h>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>
#include <freertos/stream_buffer.h>
#include <host/ble_gap.h>
#include <services/gap/ble_svc_gap.h>

#include <algorithm>
#include <cstdio>

namespace ble_setup {
namespace {

constexpr size_t received_buffer_size = 1024;
constexpr size_t event_queue_length = 8;
constexpr uint16_t no_connection = 0xffff;
constexpr uint16_t preferred_mtu = 517;
constexpr uint16_t minimum_mtu = 23;

BLEServer* server = nullptr;
BLECharacteristic* reply_characteristic = nullptr;
StreamBufferHandle_t received_bytes = nullptr;
QueueHandle_t events = nullptr;
volatile uint16_t connection_handle = no_connection;

void post_event(EventType type, const ble_addr_t& address, int status) {
  Event event;
  event.type = type;
  event.status = status;
  // NimBLE keeps addresses least significant byte first.
  snprintf(event.peer_address, sizeof(event.peer_address), "%02x:%02x:%02x:%02x:%02x:%02x", address.val[5],
           address.val[4], address.val[3], address.val[2], address.val[1], address.val[0]);
  xQueueSend(events, &event, 0);
}

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer*, ble_gap_conn_desc* description) override {
    connection_handle = description->conn_handle;
    post_event(EventType::connected, description->peer_id_addr, 0);
  }

  void onDisconnect(BLEServer*, ble_gap_conn_desc* description) override {
    connection_handle = no_connection;
    post_event(EventType::disconnected, description->peer_id_addr, 0);
  }
};

class SecurityCallbacks : public BLESecurityCallbacks {
  // With no input or output on either side, pairing is "Just Works": nothing to show
  // or confirm. These callbacks exist only to accept it.
  uint32_t onPassKeyRequest() override { return 0; }
  void onPassKeyNotify(uint32_t) override {}
  bool onSecurityRequest() override { return true; }
  bool onConfirmPIN(uint32_t) override { return true; }
  bool onAuthorizationRequest(uint16_t, uint16_t, bool) override { return false; }

  void onAuthenticationComplete(ble_gap_conn_desc* description, int status) override {
    const bool encrypted = status == 0 && description->sec_state.encrypted;
    post_event(encrypted ? EventType::paired : EventType::pairing_failed, description->peer_id_addr, status);
  }
};

class CommandCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic* characteristic) override {
    const String value = characteristic->getValue();
    if (value.length() > 0) {
      xStreamBufferSend(received_bytes, value.c_str(), value.length(), 0);
    }
  }
};

}  // namespace

void begin(const std::string& device_name) {
  received_bytes = xStreamBufferCreate(received_buffer_size, 1);
  events = xQueueCreate(event_queue_length, sizeof(Event));

  BLEDevice::init(device_name.c_str());
  BLEDevice::setMTU(preferred_mtu);

  BLESecurity* security = new BLESecurity();
  security->setCapability(ESP_IO_CAP_NONE);
  security->setAuthenticationMode(true /* bonding */, false /* MITM: impossible without IO */,
                                  true /* LE Secure Connections */);
  BLEDevice::setSecurityCallbacks(new SecurityCallbacks());

  server = BLEDevice::createServer();
  server->setCallbacks(new ServerCallbacks());
  server->advertiseOnDisconnect(false);

  BLEService* service = server->createService(service_uuid);
  BLECharacteristic* command_characteristic = service->createCharacteristic(
      command_characteristic_uuid, BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_ENC);
  command_characteristic->setCallbacks(new CommandCallbacks());
  // READ_ENC also makes the library send indications only over encrypted links.
  reply_characteristic = service->createCharacteristic(
      reply_characteristic_uuid, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_READ_ENC |
                                     BLECharacteristic::PROPERTY_INDICATE);
  service->start();

  BLEAdvertising* advertising = BLEDevice::getAdvertising();
  advertising->addServiceUUID(service_uuid);
  advertising->setScanResponse(true);
}

void set_device_name(const std::string& device_name) {
  ble_svc_gap_device_name_set(device_name.c_str());
  BLEAdvertising* advertising = BLEDevice::getAdvertising();
  advertising->setName(device_name.c_str());
  if (advertising->isAdvertising()) {
    BLEDevice::stopAdvertising();
    BLEDevice::startAdvertising();
  }
}

void update_advertising(bool wanted) {
  BLEAdvertising* advertising = BLEDevice::getAdvertising();
  const bool should_advertise = wanted && !client_connected();
  if (should_advertise && !advertising->isAdvertising()) {
    BLEDevice::startAdvertising();
  } else if (!should_advertise && advertising->isAdvertising()) {
    BLEDevice::stopAdvertising();
  }
}

bool client_connected() { return connection_handle != no_connection; }

void disconnect_client() {
  const uint16_t handle = connection_handle;
  if (handle != no_connection) {
    server->disconnect(handle);
  }
}

bool next_event(Event& event) { return xQueueReceive(events, &event, 0) == pdTRUE; }

std::string take_received_bytes() {
  std::string bytes;
  char chunk[128];
  size_t received;
  while ((received = xStreamBufferReceive(received_bytes, chunk, sizeof(chunk), 0)) > 0) {
    bytes.append(chunk, received);
  }
  return bytes;
}

void send_text(const std::string& text) {
  const uint16_t handle = connection_handle;
  if (handle == no_connection || text.empty()) {
    return;
  }
  uint16_t mtu = server->getPeerMTU(handle);
  if (mtu < minimum_mtu) {
    mtu = minimum_mtu;
  }
  const size_t chunk_size = mtu - 3;
  for (size_t offset = 0; offset < text.size() && client_connected(); offset += chunk_size) {
    const size_t length = std::min(chunk_size, text.size() - offset);
    reply_characteristic->setValue(reinterpret_cast<const uint8_t*>(text.data() + offset), length);
    reply_characteristic->indicate();  // waits for the client's confirmation
  }
}

}  // namespace ble_setup
