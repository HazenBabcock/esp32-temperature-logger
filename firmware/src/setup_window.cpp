#include "setup_window.h"

SetupWindow::Change SetupWindow::update(uint32_t now_ms, bool button_pressed, bool always_open,
                                        bool client_connected) {
  opened_by_button_ = false;
  bool button_hold_completed = false;
  if (button_pressed && !button_was_pressed_) {
    button_pressed_since_ms_ = now_ms;
  }
  if (!button_pressed) {
    button_hold_handled_ = false;
  } else if (!button_hold_handled_ && now_ms - button_pressed_since_ms_ >= button_hold_ms) {
    button_hold_handled_ = true;
    button_hold_completed = true;
  }
  button_was_pressed_ = button_pressed;

  if (button_hold_completed || client_connected) {
    timed_window_active_ = true;
    last_activity_ms_ = now_ms;
  } else if (timed_window_active_ && now_ms - last_activity_ms_ >= open_duration_ms) {
    timed_window_active_ = false;
  }

  const bool was_open = open_;
  open_ = always_open || timed_window_active_;
  if (open_ && !was_open) {
    opened_by_button_ = button_hold_completed;
    return Change::opened;
  }
  if (!open_ && was_open) {
    return Change::closed;
  }
  return Change::none;
}
