import asyncio

import pytest

from esp32_temperature_logger import ble_configure
from esp32_temperature_logger.device_commands import DeviceCommandError, ReplyCollector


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
