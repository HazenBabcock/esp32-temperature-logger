"""Changes the ESP32's settings over Bluetooth LE, with the same commands as the USB
configure tool (docs/protocol.md describes them).

The device accepts Bluetooth connections only while its setup window is open: always
while WiFi isn't set up, otherwise for 5 minutes after holding its Boot button for 2
seconds. Its LED pulses blue while the window is open. The link is encrypted after
"Just Works" pairing (no PIN) with bonding. On Linux, pair once with bluetoothctl
(see the README); after that the laptop and device remember each other.
"""

from __future__ import annotations

import argparse
import asyncio
import sys
import time

from esp32_temperature_logger import device_commands
from esp32_temperature_logger.device_commands import (
    DeviceCommandError,
    ReplyCollector,
    add_command_subparsers,
    device_command_lines,
    print_slow_reply_notice,
    run_device_session,
)

service_uuid = "8788dac3-3ba1-49ad-8660-e74066c41361"
command_characteristic_uuid = "b29be453-729e-4d29-be2c-31f255ad3687"
reply_characteristic_uuid = "b59034c3-4b5e-4b4a-9274-e3b213760ca9"
default_scan_seconds = 6.0
minimum_write_size = 20


async def find_devices(scan_seconds: float) -> list[tuple[object, object]]:
    """Returns (device, advertisement) pairs for devices advertising the setup service,
    strongest signal first."""
    from bleak import BleakScanner

    found = await BleakScanner.discover(timeout=scan_seconds, service_uuids=[service_uuid], return_adv=True)
    return sorted(found.values(), key=lambda pair: pair[1].rssi, reverse=True)


async def choose_device(selector: str | None, scan_seconds: float):
    found = await find_devices(scan_seconds)
    if selector:
        wanted = selector.lower()
        matches = [
            device for device, advertisement in found
            if device.address.lower() == wanted or (advertisement.local_name or "").lower() == wanted
        ]
    else:
        matches = [device for device, _ in found]
    if len(matches) == 1:
        return matches[0]
    if not matches:
        raise DeviceCommandError(
            "no device found" + (f" matching {selector}" if selector else "")
            + ": is its setup window open? Hold Boot for 2 s until the LED pulses blue"
        )
    names = ", ".join(f"{device.name} ({device.address})" for device in matches)
    raise DeviceCommandError(f"{len(matches)} devices found, choose one with --device: {names}")


async def send_command(client, command_line: str) -> None:
    # 20-byte pieces fit any link. bleak only knows the negotiated MTU on BlueZ through
    # a private call, and commands are short, so bigger pieces would save little.
    data = command_line.encode("utf-8") + b"\n"
    for offset in range(0, len(data), minimum_write_size):
        await client.write_gatt_char(command_characteristic_uuid, data[offset:offset + minimum_write_size], response=True)


async def receive_reply(received: asyncio.Queue, timeout_seconds: float, on_slow_reply=print_slow_reply_notice) -> list[str]:
    collector = ReplyCollector()
    start_time = time.monotonic()
    slow_reply_noticed = False
    while True:
        waited_seconds = time.monotonic() - start_time
        if waited_seconds >= timeout_seconds:
            raise DeviceCommandError(f"no reply within {timeout_seconds:.0f} s")
        if not slow_reply_noticed and not collector.started and waited_seconds > device_commands.slow_reply_notice_seconds:
            on_slow_reply()
            slow_reply_noticed = True
        try:
            data = await asyncio.wait_for(received.get(), timeout=0.5)
        except asyncio.TimeoutError:
            continue
        reply_lines = collector.feed(data)
        if reply_lines is not None:
            return reply_lines


async def pair_if_needed(client) -> None:
    """Pairs before anything needs encryption, so a missing bond gives a clear error
    rather than a dropped connection. Returns at once when already bonded."""
    try:
        await client.pair()
    except NotImplementedError:
        pass  # backends that pair on demand
    except Exception as error:
        # On BlueZ, pairing fails while no pairing agent is registered, because the
        # adapter then isn't bondable.
        raise DeviceCommandError(
            f"pairing failed ({error}). On Linux, pair once with bluetoothctl: see the README"
        ) from error


async def run_over_bluetooth(
    selector: str | None,
    scan_seconds: float,
    arguments: argparse.Namespace,
    command_lines: list[tuple[str, float]],
) -> None:
    from bleak import BleakClient

    device = await choose_device(selector, scan_seconds)
    print(f"connecting to {device.name} ({device.address})", file=sys.stderr)
    received: asyncio.Queue = asyncio.Queue()
    async with BleakClient(device) as client:
        await pair_if_needed(client)
        await client.start_notify(reply_characteristic_uuid, lambda _characteristic, data: received.put_nowait(bytes(data)))

        async def run_command(command_line: str, timeout_seconds: float) -> list[str]:
            await send_command(client, command_line)
            return await receive_reply(received, timeout_seconds)

        await run_device_session(arguments, command_lines, run_command)


async def print_scan(scan_seconds: float) -> None:
    found = await find_devices(scan_seconds)
    if not found:
        print("no devices with an open setup window found")
    for device, advertisement in found:
        print(f"{advertisement.local_name or device.name}  {device.address}  {advertisement.rssi} dBm")


def main(argument_list: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--device", help="device name or Bluetooth address (default: the only device found)")
    parser.add_argument(
        "--scan-seconds",
        type=float,
        default=default_scan_seconds,
        help="how long to look for devices (default: %(default)s)",
    )
    subcommands = add_command_subparsers(parser)
    subcommands.add_parser("scan", help="list devices whose setup window is open")
    arguments = parser.parse_args(argument_list)

    try:
        if arguments.command == "scan":
            asyncio.run(print_scan(arguments.scan_seconds))
        else:
            command_lines = device_command_lines(arguments)
            asyncio.run(run_over_bluetooth(arguments.device, arguments.scan_seconds, arguments, command_lines))
    except DeviceCommandError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    except ImportError:
        print("error: install bleak for Bluetooth: pip install -e '.[bluetooth]'", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        return 130
    return 0


if __name__ == "__main__":
    sys.exit(main())
