"""Changes the ESP32's settings over USB serial (docs/protocol.md lists them).

The WiFi password and ntfy token are typed at a hidden prompt (the "wifi" and
"token" commands), so they never appear in shell history. Stop the logger first: both
need the serial port to themselves.
"""

from __future__ import annotations

import argparse
import getpass
import sys
import time

import serial

from esp32_temperature_logger.cli import baud_rate, default_port_pattern, resolve_port

# The firmware reads commands only between publish cycles, and a cycle (WiFi, NTP and
# up to four HTTPS posts) can take over a minute. A command sent mid-cycle waits for it.
reply_timeout_seconds = 120.0
publish_reply_timeout_seconds = 240.0  # one cycle already running, then the requested one
slow_reply_notice_seconds = 3.0
startup_drain_seconds = 0.5
secret_keys = {"wifi_password", "ntfy_token"}


class DeviceCommandError(Exception):
    pass


def print_slow_reply_notice() -> None:
    print("waiting for the device, which is probably in the middle of a publish...", file=sys.stderr)


def run_device_command(port, command_line: str, timeout_seconds: float, on_slow_reply=print_slow_reply_notice) -> list[str]:
    """Sends one command and returns the reply's status lines without the "# " marker,
    ending with "ok". Raises DeviceCommandError on an "error:" reply or a timeout.
    JSON reading lines that arrive meanwhile are skipped. Calls on_slow_reply once if
    the reply takes longer than slow_reply_notice_seconds."""
    port.write(command_line.encode("utf-8") + b"\n")
    port.flush()
    reply_lines: list[str] = []
    pending_bytes = b""
    start_time = time.monotonic()
    deadline = start_time + timeout_seconds
    slow_reply_noticed = False
    while time.monotonic() < deadline:
        if not slow_reply_noticed and not reply_lines and time.monotonic() - start_time > slow_reply_notice_seconds:
            on_slow_reply()
            slow_reply_noticed = True
        pending_bytes += port.read(4096)
        *complete_lines, pending_bytes = pending_bytes.split(b"\n")
        for complete_line in complete_lines:
            text = complete_line.decode("utf-8", errors="replace").strip()
            if not text.startswith("#"):
                continue
            status_text = text[1:].strip()
            if status_text.startswith("error:"):
                raise DeviceCommandError(status_text[len("error:"):].strip())
            reply_lines.append(status_text)
            if status_text == "ok":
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


def device_command_lines(arguments: argparse.Namespace) -> list[tuple[str, float]]:
    """The command lines to send, each with its reply timeout. Prompts for secrets."""
    if arguments.command == "show":
        return [("config", reply_timeout_seconds)]
    if arguments.command == "status":
        return [("status", reply_timeout_seconds)]
    if arguments.command == "publish-now":
        return [("publish-now", publish_reply_timeout_seconds)]
    if arguments.command == "set":
        if arguments.key in secret_keys:
            raise DeviceCommandError(f"set {arguments.key} with the hidden prompt: use 'wifi' or 'token'")
        return [(f"config {arguments.key} {arguments.value}", reply_timeout_seconds)]
    if arguments.command == "clear":
        return [(f"config {arguments.key}", reply_timeout_seconds)]
    if arguments.command == "wifi":
        network_name = input("WiFi network name (2.4 GHz): ")
        password = getpass.getpass("WiFi password (hidden): ")
        return [
            (f"config wifi_ssid {network_name}", reply_timeout_seconds),
            (f"config wifi_password {password}", reply_timeout_seconds),
        ]
    if arguments.command == "token":
        token = getpass.getpass("ntfy access token (hidden, empty to clear): ")
        return [(f"config ntfy_token {token}", reply_timeout_seconds)]
    raise DeviceCommandError(f"unknown command {arguments.command}")


def main(argument_list: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument(
        "--port",
        default=default_port_pattern,
        help="serial port, or a glob that must match exactly one port (default: %(default)s)",
    )
    subcommands = parser.add_subparsers(dest="command", required=True)
    subcommands.add_parser("show", help="show the settings (secrets only as set / not set)")
    subcommands.add_parser("status", help="show the clock, stored readings and last publish result")
    subcommands.add_parser("publish-now", help="take an extra reading and publish now")
    set_parser = subcommands.add_parser("set", help="set a setting")
    set_parser.add_argument("key")
    set_parser.add_argument("value")
    clear_parser = subcommands.add_parser("clear", help="restore a setting to its default")
    clear_parser.add_argument("key")
    subcommands.add_parser("wifi", help="set the WiFi network and password (hidden prompt)")
    subcommands.add_parser("token", help="set the ntfy access token (hidden prompt)")
    arguments = parser.parse_args(argument_list)

    try:
        command_lines = device_command_lines(arguments)
        with open_device_port(arguments.port) as port:
            for command_line, timeout_seconds in command_lines:
                for reply_line in run_device_command(port, command_line, timeout_seconds):
                    if reply_line != "ok":
                        print(reply_line)
    except DeviceCommandError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        return 130
    return 0


if __name__ == "__main__":
    sys.exit(main())
