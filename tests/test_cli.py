import datetime
import signal
import subprocess
import sys
import time


def test_sigterm_stops_the_logger_and_is_logged(tmp_path):
    logger_process = subprocess.Popen(
        [
            sys.executable,
            "-m",
            "esp32_temperature_logger.cli",
            "--port",
            str(tmp_path / "no-such-port-*"),
            "--output-dir",
            str(tmp_path / "logs"),
            "--reconnect-seconds",
            "0.1",
        ],
        stdout=subprocess.PIPE,
        text=True,
    )
    status_log_path = tmp_path / "logs" / datetime.date.today().isoformat() / "status.log"
    deadline = time.monotonic() + 10
    while "logger waiting" not in (status_log_path.read_text() if status_log_path.exists() else ""):
        assert time.monotonic() < deadline, "logger never reported waiting for the port"
        time.sleep(0.05)

    logger_process.send_signal(signal.SIGTERM)
    assert logger_process.wait(timeout=10) == 0

    status_messages = [line.split(" ", 1)[1] for line in status_log_path.read_text().splitlines()]
    assert status_messages[0].startswith("logger started")
    assert status_messages[1].startswith("logger waiting: no serial port matches")
    assert status_messages[-1] == "logger stopped"
    assert len(status_messages) == 3
