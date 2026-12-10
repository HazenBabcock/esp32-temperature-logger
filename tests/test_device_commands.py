import argparse
import asyncio
import re

import pytest

from esp32_temperature_logger import ble_configure
from esp32_temperature_logger.device_commands import (
    DeviceCommandError,
    ReplyCollector,
    generate_topic,
    parse_settings,
    run_device_session,
    topic_link,
)


def test_collector_waits_for_ok_across_pieces():
    collector = ReplyCollector()
    assert collector.feed(b"# network -48 WPA2 Ho") is None
    assert not collector.started
    assert collector.feed(b"me net\n# 1 networks fo") is None
    assert collector.started
    assert collector.feed(b"und\n# ok\n") == ["network -48 WPA2 Home net", "1 networks found", "ok"]


def test_collector_raises_on_error_reply():
    collector = ReplyCollector()
    with pytest.raises(DeviceCommandError, match="reading_interval_s must be"):
        collector.feed(b"# error: reading_interval_s must be 60-86400 and divide 86400\n")


class FakeBluetoothClient:
    def __init__(self, mtu_size: int):
        self.mtu_size = mtu_size
        self.writes: list[tuple[str, bytes, bool]] = []

    async def write_gatt_char(self, uuid: str, data: bytes, response: bool) -> None:
        self.writes.append((uuid, data, response))


def test_bluetooth_commands_are_split_to_fit_the_mtu():
    client = FakeBluetoothClient(mtu_size=23)
    command_line = "config device_name Living room shelf"
    asyncio.run(ble_configure.send_command(client, command_line))
    assert all(len(data) <= 20 for _, data, _ in client.writes)
    assert all(uuid == ble_configure.command_characteristic_uuid and response for uuid, _, response in client.writes)
    assert b"".join(data for _, data, _ in client.writes) == command_line.encode() + b"\n"


def test_bluetooth_reply_is_reassembled_from_indications():
    async def scenario():
        received = asyncio.Queue()
        for piece in [b"# device_name Liv", b"ing room\n# o", b"k\n"]:
            received.put_nowait(piece)
        return await ble_configure.receive_reply(received, 5.0, on_slow_reply=lambda: None)

    assert asyncio.run(scenario()) == ["device_name Living room", "ok"]


def test_bluetooth_reply_times_out():
    async def scenario():
        return await ble_configure.receive_reply(asyncio.Queue(), 0.6, on_slow_reply=lambda: None)

    with pytest.raises(DeviceCommandError, match="no reply"):
        asyncio.run(scenario())


# ---- new-topic and the topic link ----


class FakeDevice:
    """Answers config commands like the firmware does, and records what was sent."""

    def __init__(self, topic: str, server: str = "https://ntfy.sh"):
        self.settings = {"wifi_ssid": "Home", "ntfy_server": server, "ntfy_topic": topic, "device_name": "esp32-5342"}
        self.sent: list[str] = []

    async def run_command(self, command_line: str, timeout_seconds: float) -> list[str]:
        self.sent.append(command_line)
        if command_line == "config":
            return [f"{key} {value}" for key, value in self.settings.items()] + ["ok"]
        _, key, value = command_line.split(" ", 2)
        self.settings[key] = value
        return [f"{key} {value}", "ok"]


def run_session(device: FakeDevice, command: str, **options) -> None:
    arguments = argparse.Namespace(command=command, **options)
    command_lines = [("config", 1.0)] if command == "show" else []
    asyncio.run(run_device_session(arguments, command_lines, device.run_command))


def test_generated_topics_are_long_and_random():
    topic = generate_topic()
    assert re.fullmatch(r"esp32tl-[0-9a-f]{24}", topic)
    assert generate_topic() != topic


def test_topic_link_uses_the_server():
    assert topic_link("https://ntfy.example.com/", "abc") == "https://ntfy.example.com/abc"
    assert topic_link("", "abc") == "https://ntfy.sh/abc"


def test_settings_parse_with_empty_values_and_spaces():
    assert parse_settings(["wifi_ssid My Home", "ntfy_topic ", "ok"]) == {"wifi_ssid": "My Home", "ntfy_topic": ""}


def test_new_topic_refuses_to_replace_a_topic_without_the_option():
    device = FakeDevice(topic="esp32tl-0123456789abcdef01234567")
    with pytest.raises(DeviceCommandError, match="--replace"):
        run_session(device, "new-topic", replace=False)
    assert device.sent == ["config"]
    assert device.settings["ntfy_topic"] == "esp32tl-0123456789abcdef01234567"


def test_new_topic_sets_a_topic_and_prints_its_link(capsys):
    device = FakeDevice(topic="")
    run_session(device, "new-topic", replace=False)
    new_topic = device.settings["ntfy_topic"]
    assert re.fullmatch(r"esp32tl-[0-9a-f]{24}", new_topic)
    assert device.sent == ["config", f"config ntfy_topic {new_topic}"]
    assert f"ntfy link: https://ntfy.sh/{new_topic}" in capsys.readouterr().out


def test_new_topic_replaces_with_the_option():
    device = FakeDevice(topic="esp32tl-0123456789abcdef01234567")
    run_session(device, "new-topic", replace=True)
    assert device.settings["ntfy_topic"] != "esp32tl-0123456789abcdef01234567"


def test_show_prints_the_topic_link(capsys):
    run_session(FakeDevice(topic="esp32tl-abc", server="https://ntfy.example.com"), "show")
    output = capsys.readouterr().out
    assert "ntfy_topic esp32tl-abc" in output
    assert "ntfy link: https://ntfy.example.com/esp32tl-abc" in output
    capsys.readouterr()
    run_session(FakeDevice(topic=""), "show")
    assert "ntfy link" not in capsys.readouterr().out
