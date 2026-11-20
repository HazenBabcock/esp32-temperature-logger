#include <unity.h>

#include <cstdint>

#include "setup_window.h"

namespace {

constexpr uint32_t hold_ms = SetupWindow::button_hold_ms;
constexpr uint32_t duration_ms = SetupWindow::open_duration_ms;

// Steps time forward in 10 ms ticks, the way loop() calls update().
SetupWindow::Change run_until(SetupWindow& window, uint32_t& now_ms, uint32_t until_ms, bool button_pressed,
                              bool always_open, bool client_connected) {
  SetupWindow::Change last_change = SetupWindow::Change::none;
  while (now_ms < until_ms) {
    now_ms += 10;
    const SetupWindow::Change change = window.update(now_ms, button_pressed, always_open, client_connected);
    if (change != SetupWindow::Change::none) {
      last_change = change;
    }
  }
  return last_change;
}

}  // namespace

void setUp() {}
void tearDown() {}

void test_always_open_while_wifi_is_not_set_up() {
  SetupWindow window;
  TEST_ASSERT_TRUE(window.update(0, false, true, false) == SetupWindow::Change::opened);
  uint32_t now_ms = 0;
  run_until(window, now_ms, 3 * duration_ms, false, true, false);
  TEST_ASSERT_TRUE(window.is_open());
}

void test_short_press_does_not_open() {
  SetupWindow window;
  uint32_t now_ms = 1000;
  run_until(window, now_ms, now_ms + hold_ms - 100, true, false, false);
  run_until(window, now_ms, now_ms + 1000, false, false, false);
  TEST_ASSERT_FALSE(window.is_open());
}

void test_two_second_hold_opens_for_five_minutes() {
  SetupWindow window;
  uint32_t now_ms = 1000;
  TEST_ASSERT_TRUE(run_until(window, now_ms, 1000 + hold_ms + 20, true, false, false) == SetupWindow::Change::opened);
  const uint32_t opened_at_ms = now_ms;
  run_until(window, now_ms, now_ms + 500, false, false, false);
  run_until(window, now_ms, opened_at_ms + duration_ms - 100, false, false, false);
  TEST_ASSERT_TRUE(window.is_open());
  TEST_ASSERT_TRUE(run_until(window, now_ms, opened_at_ms + duration_ms + 100, false, false, false) ==
                   SetupWindow::Change::closed);
  TEST_ASSERT_FALSE(window.is_open());
}

void test_keeping_the_button_held_opens_only_once() {
  SetupWindow window;
  uint32_t now_ms = 0;
  run_until(window, now_ms, hold_ms + 20, true, false, false);
  TEST_ASSERT_TRUE(window.is_open());
  // Still held long after the window would have closed: it must not reopen by itself.
  run_until(window, now_ms, duration_ms + hold_ms + 1000, true, false, false);
  TEST_ASSERT_FALSE(window.is_open());
}

void test_stays_open_while_connected_and_closes_five_minutes_after_disconnect() {
  SetupWindow window;
  uint32_t now_ms = 0;
  run_until(window, now_ms, hold_ms + 20, true, false, false);
  run_until(window, now_ms, now_ms + 1000, false, false, false);
  run_until(window, now_ms, now_ms + 2 * duration_ms, false, false, true);  // a long session
  TEST_ASSERT_TRUE(window.is_open());
  const uint32_t disconnected_at_ms = now_ms;
  run_until(window, now_ms, disconnected_at_ms + duration_ms - 100, false, false, false);
  TEST_ASSERT_TRUE(window.is_open());
  run_until(window, now_ms, disconnected_at_ms + duration_ms + 100, false, false, false);
  TEST_ASSERT_FALSE(window.is_open());
}

void test_setting_up_wifi_while_connected_keeps_the_window_until_after_disconnect() {
  SetupWindow window;
  uint32_t now_ms = 0;
  window.update(now_ms, false, true, false);
  run_until(window, now_ms, 60000, false, true, true);  // new device, phone connected
  run_until(window, now_ms, 90000, false, false, true);  // WiFi now set up, still connected
  TEST_ASSERT_TRUE(window.is_open());
  run_until(window, now_ms, 90000 + duration_ms + 100, false, false, false);
  TEST_ASSERT_FALSE(window.is_open());
}

void test_millis_wrap_does_not_close_the_window_early() {
  SetupWindow window;
  uint32_t now_ms = UINT32_MAX - hold_ms - 1000;
  for (uint32_t step = 0; step < (hold_ms + 20) / 10; ++step) {
    now_ms += 10;
    window.update(now_ms, true, false, false);
  }
  TEST_ASSERT_TRUE(window.is_open());
  for (uint32_t step = 0; step < 100000 / 10; ++step) {  // past the wrap
    now_ms += 10;
    window.update(now_ms, false, false, false);
  }
  TEST_ASSERT_TRUE(window.is_open());
}

int main() {
  UNITY_BEGIN();
  RUN_TEST(test_always_open_while_wifi_is_not_set_up);
  RUN_TEST(test_short_press_does_not_open);
  RUN_TEST(test_two_second_hold_opens_for_five_minutes);
  RUN_TEST(test_keeping_the_button_held_opens_only_once);
  RUN_TEST(test_stays_open_while_connected_and_closes_five_minutes_after_disconnect);
  RUN_TEST(test_setting_up_wifi_while_connected_keeps_the_window_until_after_disconnect);
  RUN_TEST(test_millis_wrap_does_not_close_the_window_early);
  return UNITY_END();
}
