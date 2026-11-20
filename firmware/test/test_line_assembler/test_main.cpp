#include <unity.h>

#include <string>
#include <vector>

#include "line_assembler.h"

namespace {

std::vector<AssembledLine> feed_text(LineAssembler& assembler, const std::string& text) {
  return assembler.feed(text.data(), text.size());
}

}  // namespace

void setUp() {}
void tearDown() {}

void test_line_split_across_pieces_comes_out_whole() {
  LineAssembler assembler(256);
  TEST_ASSERT_EQUAL_size_t(0, feed_text(assembler, "config wifi_").size());
  TEST_ASSERT_EQUAL_size_t(0, feed_text(assembler, "ssid Home net").size());
  const std::vector<AssembledLine> lines = feed_text(assembler, "work\n");
  TEST_ASSERT_EQUAL_size_t(1, lines.size());
  TEST_ASSERT_EQUAL_STRING("config wifi_ssid Home network", lines[0].text.c_str());
  TEST_ASSERT_FALSE(lines[0].too_long);
}

void test_several_lines_in_one_piece_and_crlf_endings() {
  LineAssembler assembler(256);
  const std::vector<AssembledLine> lines = feed_text(assembler, "status\r\nhelp\r\n\r\nconfig\n");
  TEST_ASSERT_EQUAL_size_t(3, lines.size());
  TEST_ASSERT_EQUAL_STRING("status", lines[0].text.c_str());
  TEST_ASSERT_EQUAL_STRING("help", lines[1].text.c_str());
  TEST_ASSERT_EQUAL_STRING("config", lines[2].text.c_str());
}

void test_overlong_line_is_flagged_not_cut_short() {
  LineAssembler assembler(8);
  const std::vector<AssembledLine> lines = feed_text(assembler, "config wifi_password secret\nstatus\n");
  TEST_ASSERT_EQUAL_size_t(2, lines.size());
  TEST_ASSERT_TRUE(lines[0].too_long);
  TEST_ASSERT_FALSE(lines[1].too_long);
  TEST_ASSERT_EQUAL_STRING("status", lines[1].text.c_str());
}

void test_line_exactly_at_the_limit_is_accepted() {
  LineAssembler assembler(6);
  const std::vector<AssembledLine> lines = feed_text(assembler, "status\n");
  TEST_ASSERT_EQUAL_size_t(1, lines.size());
  TEST_ASSERT_FALSE(lines[0].too_long);
}

void test_clear_drops_a_partial_line() {
  LineAssembler assembler(256);
  feed_text(assembler, "config wifi_pass");
  assembler.clear();
  const std::vector<AssembledLine> lines = feed_text(assembler, "status\n");
  TEST_ASSERT_EQUAL_size_t(1, lines.size());
  TEST_ASSERT_EQUAL_STRING("status", lines[0].text.c_str());
}

int main() {
  UNITY_BEGIN();
  RUN_TEST(test_line_split_across_pieces_comes_out_whole);
  RUN_TEST(test_several_lines_in_one_piece_and_crlf_endings);
  RUN_TEST(test_overlong_line_is_flagged_not_cut_short);
  RUN_TEST(test_line_exactly_at_the_limit_is_accepted);
  RUN_TEST(test_clear_drops_a_partial_line);
  return UNITY_END();
}
