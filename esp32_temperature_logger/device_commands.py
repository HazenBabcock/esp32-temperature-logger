"""The device's text commands, shared by the USB and Bluetooth configure tools.

docs/protocol.md describes the commands. Each reply is a run of "# " status lines
that ends with "# ok" or "# error: <reason>".
"""

from __future__ import annotations

import argparse
import getpass
import secrets
import sys
from collections.abc import Awaitable, Callable

# The firmware reads commands only between publish cycles, and a cycle (WiFi, NTP and
# up to four HTTPS posts) can take over a minute. A command sent mid-cycle waits for it.
reply_timeout_seconds = 120.0
publish_reply_timeout_seconds = 240.0  # one cycle already running, then the requested one
slow_reply_notice_seconds = 3.0
secret_keys = {"wifi_password", "ntfy_token"}
default_ntfy_server = "https://ntfy.sh"
topic_prefix = "esp32tl-"  # the Android app makes topics the same way

# Sends one command line and returns its reply lines, over USB or Bluetooth.
RunCommand = Callable[[str, float], Awaitable[list[str]]]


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
    new_topic_parser = subcommands.add_parser("new-topic", help="give the device a new random ntfy topic")
    new_topic_parser.add_argument(
        "--replace",
        action="store_true",
        help="replace the device's current topic; phones following it stop getting readings",
    )
    return subcommands


def generate_topic() -> str:
    """A new random topic: on ntfy.sh, anyone who knows a topic can read it and post to it."""
    return topic_prefix + secrets.token_hex(12)


def topic_link(server: str, topic: str) -> str:
    """The topic's address, for subscribing from the ntfy app, a browser or a script."""
    return f"{(server or default_ntfy_server).rstrip('/')}/{topic}"


def parse_settings(reply_lines: list[str]) -> dict[str, str]:
    """Reads the reply to `config`: one "<key> <value>" line per setting."""
    settings = {}
    for reply_line in reply_lines:
        if reply_line == "ok":
            continue
        key, _, value = reply_line.partition(" ")
        settings[key] = value
    return settings


def device_command_lines(arguments: argparse.Namespace) -> list[tuple[str, float]]:
    """The command lines to send, each with its reply timeout. Prompts for secrets, so
    the prompts come before connecting. new-topic decides on the device's reply, in
    run_device_session."""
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
    if arguments.command == "new-topic":
        return []
    raise DeviceCommandError(f"unknown command {arguments.command}")


async def run_device_session(
    arguments: argparse.Namespace,
    command_lines: list[tuple[str, float]],
    run_command: RunCommand,
) -> None:
    """Runs the chosen command on a connected device and prints the results."""
    if arguments.command == "new-topic":
        await set_new_topic(arguments.replace, run_command)
        return
    for command_line, timeout_seconds in command_lines:
        reply_lines = await run_command(command_line, timeout_seconds)
        print_reply(reply_lines)
        if arguments.command == "show":
            settings = parse_settings(reply_lines)
            if settings.get("ntfy_topic"):
                print(f"ntfy link: {topic_link(settings.get('ntfy_server', ''), settings['ntfy_topic'])}")


async def set_new_topic(replace: bool, run_command: RunCommand) -> None:
    settings = parse_settings(await run_command("config", reply_timeout_seconds))
    current_topic = settings.get("ntfy_topic", "")
    if current_topic and not replace:
        raise DeviceCommandError(
            f"the device already publishes to {current_topic}. A new topic cuts off every phone "
            "following that one. To change it anyway, run again with --replace, then move each phone "
            "over in the app: the device's menu, Device settings (Bluetooth), Follow it as it is."
        )
    topic = generate_topic()
    print_reply(await run_command(f"config ntfy_topic {topic}", reply_timeout_seconds))
    print(f"ntfy link: {topic_link(settings.get('ntfy_server', ''), topic)}")


def print_reply(reply_lines: list[str]) -> None:
    for reply_line in reply_lines:
        if reply_line != "ok":
            print(reply_line)
