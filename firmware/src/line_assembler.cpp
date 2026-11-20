#include "line_assembler.h"

std::vector<AssembledLine> LineAssembler::feed(const char* bytes, size_t length) {
  std::vector<AssembledLine> lines;
  for (size_t index = 0; index < length; ++index) {
    const char character = bytes[index];
    if (character == '\n' || character == '\r') {
      if (!pending_.empty() || pending_too_long_) {
        AssembledLine line;
        line.text = pending_;
        line.too_long = pending_too_long_;
        lines.push_back(line);
      }
      clear();
    } else if (pending_.size() < max_line_length_) {
      pending_ += character;
    } else {
      pending_too_long_ = true;
    }
  }
  return lines;
}

void LineAssembler::clear() {
  pending_.clear();
  pending_too_long_ = false;
}
