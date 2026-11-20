"""Changes the ESP32's settings over USB serial (docs/protocol.md lists them).

The WiFi password and ntfy token are typed at a hidden prompt (the "wifi" and
"token" commands), so they never appear in shell history. Stop the logger first: both
need the serial port to themselves.
"""

from __future__ import annotations

import argparse
import asyncio
import sys
import time

import serial

from esp32_temperature_logger.cli import baud_rate, default_port_pattern, resolve_port
from esp32_temperature_logger.device_commands import (
    DeviceCommandError,
    ReplyCollector,
    add_command_subparsers,
    device_command_lines,
    print_slow_reply_notice,
    run_device_session,
)
from esp32_temperature_logger import device_commands

startup_drain_seconds = 0.5


def run_device_command(port, command_line: str, timeout_seconds: float, on_slow_reply=print_slow_reply_notice) -> list[str]:
    """Sends one command and returns the reply's status lines without the "# " marker,
    ending with "ok". Raises DeviceCommandError on an "error:" reply or a timeout.
    Calls on_slow_reply once if the reply takes longer than slow_reply_notice_seconds."""
    port.write(command_line.encode("utf-8") + b"\n")
    port.flush()
    collector = ReplyCollector()
    start_time = time.monotonic()
    slow_reply_noticed = False
    while time.monotonic() - start_time < timeout_seconds:
        waited_seconds = time.monotonic() - start_time
        if not slow_reply_noticed and not collector.started and waited_seconds > device_commands.slow_reply_notice_seconds:
            on_slow_reply()
            slow_reply_noticed = True
        reply_lines = collector.feed(port.read(4096))
        if reply_lines is not None:
            return reply_lines
    raise DeviceCommandError(f"no reply within {timeout_seconds:.0f} s")


def open_device_port(port_pattern: str):
    port_path, problem = resolve_port(port_pattern)
    if port_path is None:
        raise DeviceCommandError(problem)
    try:
        port = serial.Serial(port_path, baud_rate, timeout=0.1, exclusive=True)
    except serial.SerialException as error:
        raise DeviceCommandError(f"could not open {port_path} (is the logger running?): {error}") from error
    # Opening the port makes the firmware print its startup summary; drop it.
    time.sleep(startup_drain_seconds)
    port.reset_input_buffer()
    return port


def main(argument_list: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument(
        "--port",
        default=default_port_pattern,
        help="serial port, or a glob that must match exactly one port (default: %(default)s)",
    )
    add_command_subparsers(parser)
    arguments = parser.parse_args(argument_list)

    try:
        command_lines = device_command_lines(arguments)
        with open_device_port(arguments.port) as port:

            async def run_command(command_line: str, timeout_seconds: float) -> list[str]:
                return run_device_command(port, command_line, timeout_seconds)

            asyncio.run(run_device_session(arguments, command_lines, run_command))
    except DeviceCommandError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        return 130
    return 0


if __name__ == "__main__":
    sys.exit(main())
