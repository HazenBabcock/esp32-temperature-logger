import pytest

from esp32_temperature_logger.configure import DeviceCommandError, run_device_command


class FakeDevicePort:
    """Answers each written command line with canned output, split into small reads."""

    def __init__(self, replies: dict[str, bytes]):
        self.replies = replies
        self.pending_output = b""
        self.written_lines: list[str] = []

    def write(self, data: bytes) -> None:
        command_line = data.decode().rstrip("\n")
        self.written_lines.append(command_line)
        self.pending_output += self.replies.get(command_line, b"")

    def flush(self) -> None:
        pass

    def read(self, size: int) -> bytes:
        chunk, self.pending_output = self.pending_output[:7], self.pending_output[7:]
        return chunk


def test_reply_lines_end_with_ok_and_skip_reading_lines():
    port = FakeDevicePort({
        "config": (
            b"# wifi_ssid Home\r\n"
            b'{"uptime_ms": 1, "temperature_c": 20.0, "relative_humidity_percent": 50.0, "pressure_hpa": 1000.0}\r\n'
            b"# wifi_password (set)\r\n# ok\r\n"
        ),
    })
    assert run_device_command(port, "config", 1.0) == ["wifi_ssid Home", "wifi_password (set)", "ok"]
    assert port.written_lines == ["config"]


def test_error_reply_raises_with_the_reason():
    port = FakeDevicePort({"config colour blue": b"# error: unknown setting colour\n"})
    with pytest.raises(DeviceCommandError, match="unknown setting colour"):
        run_device_command(port, "config colour blue", 1.0)


def test_missing_reply_times_out():
    port = FakeDevicePort({})
    with pytest.raises(DeviceCommandError, match="no reply"):
        run_device_command(port, "status", 0.2, on_slow_reply=lambda: None)


def test_slow_reply_gives_one_notice(monkeypatch):
    monkeypatch.setattr("esp32_temperature_logger.device_commands.slow_reply_notice_seconds", 0.05)
    notices = []
    port = FakeDevicePort({})
    with pytest.raises(DeviceCommandError):
        run_device_command(port, "status", 0.3, on_slow_reply=lambda: notices.append("slow"))
    assert notices == ["slow"]
