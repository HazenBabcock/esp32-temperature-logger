"""The device's text commands, shared by the USB and Bluetooth configure tools.

docs/protocol.md describes the commands. Each reply is a run of "# " status lines
that ends with "# ok" or "# error: <reason>".
"""

from __future__ import annotations

import argparse
import getpass
import sys

# The firmware reads commands only between publish cycles, and a cycle (WiFi, NTP and
# up to four HTTPS posts) can take over a minute. A command sent mid-cycle waits for it.
reply_timeout_seconds = 120.0
publish_reply_timeout_seconds = 240.0  # one cycle already running, then the requested one
slow_reply_notice_seconds = 3.0
secret_keys = {"wifi_password", "ntfy_token"}


class DeviceCommandError(Exception):
    pass


def print_slow_reply_notice() -> None:
    print("waiting for the device (a publish or WiFi scan can take a minute)...", file=sys.stderr)


class ReplyCollector:
    """Collects the reply to one command from device output that arrives in pieces.
    Lines that aren't status lines (the USB port's JSON readings) are skipped."""

    def __init__(self) -> None:
        self.pending_bytes = b""
        self.reply_lines: list[str] = []

    def feed(self, data: bytes) -> list[str] | None:
        """Returns the reply's status lines without the "# " marker, ending with "ok",
        once the reply is complete, and None until then. Raises DeviceCommandError on
        an "error:" reply."""
        self.pending_bytes += data
        *complete_lines, self.pending_bytes = self.pending_bytes.split(b"\n")
        for complete_line in complete_lines:
            text = complete_line.decode("utf-8", errors="replace").strip()
            if not text.startswith("#"):
                continue
            status_text = text[1:].strip()
            if status_text.startswith("error:"):
                raise DeviceCommandError(status_text[len("error:"):].strip())
            self.reply_lines.append(status_text)
            if status_text == "ok":
                return self.reply_lines
        return None

    @property
    def started(self) -> bool:
        return bool(self.reply_lines)


def add_command_subparsers(parser: argparse.ArgumentParser) -> argparse._SubParsersAction:
    subcommands = parser.add_subparsers(dest="command", required=True)
    subcommands.add_parser("show", help="show the settings (secrets only as set / not set)")
    subcommands.add_parser("status", help="show the clock, stored readings and last publish result")
    subcommands.add_parser("wifi-scan", help="list the WiFi networks the device can see")
    subcommands.add_parser("publish-now", help="take an extra reading and publish now")
    set_parser = subcommands.add_parser("set", help="set a setting")
    set_parser.add_argument("key")
    set_parser.add_argument("value")
    clear_parser = subcommands.add_parser("clear", help="restore a setting to its default")
    clear_parser.add_argument("key")
    subcommands.add_parser("wifi", help="set the WiFi network and password (hidden prompt)")
    subcommands.add_parser("token", help="set the ntfy access token (hidden prompt)")
    return subcommands


def device_command_lines(arguments: argparse.Namespace) -> list[tuple[str, float]]:
    """The command lines to send, each with its reply timeout. Prompts for secrets."""
    if arguments.command == "show":
        return [("config", reply_timeout_seconds)]
    if arguments.command == "status":
        return [("status", reply_timeout_seconds)]
    if arguments.command == "wifi-scan":
        return [("wifi-scan", reply_timeout_seconds)]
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


def print_reply(reply_lines: list[str]) -> None:
    for reply_line in reply_lines:
        if reply_line != "ok":
            print(reply_line)
