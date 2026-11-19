"""Writes readings and status messages to one folder per day.

    <output_dir>/<YYYY-MM-DD>/readings.csv   one row per reading
    <output_dir>/<YYYY-MM-DD>/status.log     firmware status messages and logger events

The day is the local date of the laptop timestamp. Timestamps are ISO 8601 with the
UTC offset, so rows stay unambiguous across daylight-saving changes.
"""

from __future__ import annotations

import csv
import datetime
import pathlib
from typing import TextIO

from esp32_temperature_logger.readings import Reading

readings_file_name = "readings.csv"
status_file_name = "status.log"
csv_columns = [
    "timestamp",
    "uptime_ms",
    "temperature_c",
    "relative_humidity_percent",
    "pressure_hpa",
]


def format_timestamp(timestamp: datetime.datetime) -> str:
    return timestamp.isoformat(timespec="seconds")


class DailyFiles:
    def __init__(self, output_dir: pathlib.Path):
        self.output_dir = output_dir
        self.current_date: datetime.date | None = None
        self.readings_file: TextIO | None = None
        self.readings_writer = None
        self.status_file: TextIO | None = None

    def write_reading(self, timestamp: datetime.datetime, reading: Reading) -> None:
        self._switch_to_date(timestamp.date())
        self.readings_writer.writerow([
            format_timestamp(timestamp),
            reading.uptime_ms,
            f"{reading.temperature_c:.2f}",
            f"{reading.relative_humidity_percent:.2f}",
            f"{reading.pressure_hpa:.2f}",
        ])
        self.readings_file.flush()

    def write_status(self, timestamp: datetime.datetime, message: str) -> None:
        self._switch_to_date(timestamp.date())
        self.status_file.write(f"{format_timestamp(timestamp)} {message}\n")
        self.status_file.flush()

    def close(self) -> None:
        for open_file in (self.readings_file, self.status_file):
            if open_file is not None:
                open_file.close()
        self.readings_file = None
        self.readings_writer = None
        self.status_file = None
        self.current_date = None

    def __enter__(self) -> DailyFiles:
        return self

    def __exit__(self, *exception_info) -> None:
        self.close()

    def _switch_to_date(self, date: datetime.date) -> None:
        if date == self.current_date:
            return
        self.close()
        day_dir = self.output_dir / date.isoformat()
        day_dir.mkdir(parents=True, exist_ok=True)
        readings_path = day_dir / readings_file_name
        needs_header = not readings_path.exists() or readings_path.stat().st_size == 0
        self.readings_file = open(readings_path, "a", newline="")
        self.readings_writer = csv.writer(self.readings_file)
        if needs_header:
            self.readings_writer.writerow(csv_columns)
            self.readings_file.flush()
        self.status_file = open(day_dir / status_file_name, "a")
        self.current_date = date
