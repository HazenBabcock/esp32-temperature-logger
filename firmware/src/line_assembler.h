// Joins bytes that arrive in pieces (USB reads, Bluetooth writes) into command lines.
// Plain C++ so it can be unit tested on the host.

#pragma once

#include <cstddef>
#include <string>
#include <vector>

struct AssembledLine {
  std::string text;       // without the line ending
  bool too_long = false;  // the line passed max_line_length; text holds only its start
};

class LineAssembler {
 public:
  explicit LineAssembler(size_t max_line_length) : max_line_length_(max_line_length) {}

  // Returns the lines completed by these bytes. Lines end at \n or \r, and empty lines
  // are skipped, so \r\n endings work. A line longer than max_line_length is returned
  // with too_long set once its ending arrives, so it is never run cut short.
  std::vector<AssembledLine> feed(const char* bytes, size_t length);

  void clear();

 private:
  size_t max_line_length_;
  std::string pending_;
  bool pending_too_long_ = false;
};
