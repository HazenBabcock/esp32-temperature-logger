// When the device accepts Bluetooth setup connections. Plain C++ so it can be unit
// tested on the host.
//
// The window is open:
// - always, while WiFi isn't set up (a new device needs no button press), or
// - from a 2-second hold of the Boot button until 5 minutes after the later of that
//   hold and the last moment a client was connected.
// Times are millis() values; differences are taken unsigned, so the 49-day wrap of
// millis() does no harm.

#pragma once

#include <cstdint>

class SetupWindow {
 public:
  static constexpr uint32_t button_hold_ms = 2000;
  static constexpr uint32_t open_duration_ms = 5 * 60 * 1000;

  enum class Change { none, opened, closed };

  // Call every pass of loop(). always_open is true while WiFi isn't set up.
  Change update(uint32_t now_ms, bool button_pressed, bool always_open, bool client_connected);

  bool is_open() const { return open_; }
  // Whether the last update() opened the window because of the Boot button.
  bool opened_by_button() const { return opened_by_button_; }

 private:
  bool open_ = false;
  bool opened_by_button_ = false;
  bool timed_window_active_ = false;
  uint32_t last_activity_ms_ = 0;  // the button hold or the last moment a client was connected
  bool button_was_pressed_ = false;
  bool button_hold_handled_ = false;
  uint32_t button_pressed_since_ms_ = 0;
};
