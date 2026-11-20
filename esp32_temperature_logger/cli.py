"""Logs BME280 readings from the ESP32 over USB serial into daily files.

Runs until interrupted (Ctrl-C or SIGTERM). If the board is unplugged or resets, the
logger records the disconnect and keeps trying to reopen the port.
"""

from __future__ import annotations

import argparse
import datetime
import glob
import pathlib
import signal
import sys
import time

import serial

from esp32_temperature_logger.daily_files import DailyFiles
from esp32_temperature_logger.readings import Reading, StatusMessage, UnparseableLine, parse_line

default_port_pattern = "/dev/serial/by-id/usb-Adafruit_Feather_ESP32-S3_*"
default_output_dir = pathlib.Path.home() / "Data" / "misc" / "esp32-logger"
baud_rate = 115200  # Ignored by the ESP32-S3's native USB port, but pyserial needs one.
read_timeout_seconds = 1.0


def now() -> datetime.datetime:
    return datetime.datetime.now().astimezone()


def resolve_port(port_pattern: str) -> tuple[str | None, str]:
    """Returns (port path, problem). The path is None when there is not exactly one match."""
    matches = sorted(glob.glob(port_pattern))
    if len(matches) == 1:
        return matches[0], ""
    if not matches:
        return None, f"no serial port matches {port_pattern}"
    return None, f"{len(matches)} serial ports match {port_pattern}: {', '.join(matches)}"


def handle_line(daily_files: DailyFiles, timestamp: datetime.datetime, line: str) -> None:
    parsed_line = parse_line(line)
    if parsed_line is None:
        return
    if isinstance(parsed_line, Reading):
        daily_files.write_reading(timestamp, parsed_line)
        print(
            f"{timestamp:%Y-%m-%d %H:%M:%S}  {parsed_line.temperature_c:6.2f} C"
            f"  {parsed_line.relative_humidity_percent:6.2f} %RH"
            f"  {parsed_line.pressure_hpa:8.2f} hPa",
            flush=True,
        )
    elif isinstance(parsed_line, StatusMessage):
        log_status(daily_files, timestamp, f"firmware: {parsed_line.text}")
    elif isinstance(parsed_line, UnparseableLine):
        log_status(daily_files, timestamp, f"unparseable line ({parsed_line.reason}): {parsed_line.text!r}")


def log_status(daily_files: DailyFiles, timestamp: datetime.datetime, message: str) -> None:
    daily_files.write_status(timestamp, message)
    print(f"{timestamp:%Y-%m-%d %H:%M:%S}  {message}", flush=True)


def log_from_port(daily_files: DailyFiles, port_path: str, silence_warning_seconds: float) -> None:
    """Reads lines until the port fails. Raises serial.SerialException or OSError."""
    with serial.Serial(port_path, baud_rate, timeout=read_timeout_seconds, exclusive=True) as port:
        log_status(daily_files, now(), f"logger connected to {port_path}")
        pending_bytes = b""
        last_data_time = time.monotonic()
        silence_reported = False
        while True:
            received_bytes = port.read(4096)
            if received_bytes:
                last_data_time = time.monotonic()
                silence_reported = False
                pending_bytes += received_bytes
                *complete_lines, pending_bytes = pending_bytes.split(b"\n")
                for complete_line in complete_lines:
                    handle_line(daily_files, now(), complete_line.decode("utf-8", errors="replace"))
            elif not silence_reported and time.monotonic() - last_data_time > silence_warning_seconds:
                log_status(daily_files, now(), f"logger warning: no data for {silence_warning_seconds:.0f} s")
                silence_reported = True


def run_logger(
    port_pattern: str,
    output_dir: pathlib.Path,
    reconnect_seconds: float,
    silence_warning_seconds: float,
) -> None:
    with DailyFiles(output_dir) as daily_files:
        log_status(daily_files, now(), f"logger started, writing to {output_dir}")
        last_problem = ""
        try:
            while True:
                port_path, problem = resolve_port(port_pattern)
                if port_path is None:
                    if problem != last_problem:
                        log_status(daily_files, now(), f"logger waiting: {problem}")
                        last_problem = problem
                    time.sleep(reconnect_seconds)
                    continue
                last_problem = ""
                try:
                    log_from_port(daily_files, port_path, silence_warning_seconds)
                except (serial.SerialException, OSError) as error:
                    log_status(daily_files, now(), f"logger disconnected: {error}")
                    time.sleep(reconnect_seconds)
        except KeyboardInterrupt:
            log_status(daily_files, now(), "logger stopped")


def stop_on_sigterm(signal_number, stack_frame) -> None:
    # A service manager stops the logger with SIGTERM; treat it like Ctrl-C so the
    # stop is logged and the files are closed.
    raise KeyboardInterrupt


def main(arguments: list[str] | None = None) -> int:
    signal.signal(signal.SIGTERM, stop_on_sigterm)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--port",
        default=default_port_pattern,
        help="serial port, or a glob that must match exactly one port (default: %(default)s)",
    )
    parser.add_argument(
        "--output-dir",
        type=pathlib.Path,
        default=default_output_dir,
        help="folder that receives one subfolder per day (default: %(default)s)",
    )
    parser.add_argument(
        "--reconnect-seconds",
        type=float,
        default=5.0,
        help="wait between attempts to reopen the port (default: %(default)s)",
    )
    parser.add_argument(
        "--silence-warning-seconds",
        type=float,
        default=180.0,
        help="log a warning when the port is open but quiet this long (default: %(default)s)",
    )
    parsed_arguments = parser.parse_args(arguments)
    run_logger(
        parsed_arguments.port,
        parsed_arguments.output_dir.expanduser(),
        parsed_arguments.reconnect_seconds,
        parsed_arguments.silence_warning_seconds,
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
