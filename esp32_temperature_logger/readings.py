"""Parses the lines the firmware prints on the USB serial port.

A reading is one JSON object per line:
    {"uptime_ms": 60012, "temperature_c": 21.43, "relative_humidity_percent": 45.20, "pressure_hpa": 1009.81}
A status message starts with "# ". Anything else (for example a line cut in half when
the logger connects mid-line) is unparseable.
"""

from __future__ import annotations

import dataclasses
import json
import math

status_marker = "#"


@dataclasses.dataclass(frozen=True)
class Reading:
    uptime_ms: int
    temperature_c: float
    relative_humidity_percent: float
    pressure_hpa: float


@dataclasses.dataclass(frozen=True)
class StatusMessage:
    text: str


@dataclasses.dataclass(frozen=True)
class UnparseableLine:
    text: str
    reason: str


ParsedLine = Reading | StatusMessage | UnparseableLine


def parse_line(line: str) -> ParsedLine | None:
    """Parses one line from the firmware. Returns None for a blank line."""
    stripped_line = line.strip()
    if not stripped_line:
        return None
    if stripped_line.startswith(status_marker):
        return StatusMessage(stripped_line[len(status_marker):].strip())
    try:
        fields = json.loads(stripped_line)
    except json.JSONDecodeError as error:
        return UnparseableLine(stripped_line, f"not JSON: {error.msg}")
    if not isinstance(fields, dict):
        return UnparseableLine(stripped_line, "JSON is not an object")
    try:
        reading = Reading(
            uptime_ms=int(fields["uptime_ms"]),
            temperature_c=float(fields["temperature_c"]),
            relative_humidity_percent=float(fields["relative_humidity_percent"]),
            pressure_hpa=float(fields["pressure_hpa"]),
        )
    except KeyError as error:
        return UnparseableLine(stripped_line, f"missing field {error.args[0]}")
    except (TypeError, ValueError) as error:
        return UnparseableLine(stripped_line, f"bad field value: {error}")
    measured_values = (
        reading.temperature_c,
        reading.relative_humidity_percent,
        reading.pressure_hpa,
    )
    if not all(math.isfinite(value) for value in measured_values):
        return UnparseableLine(stripped_line, "non-finite measurement")
    return reading
