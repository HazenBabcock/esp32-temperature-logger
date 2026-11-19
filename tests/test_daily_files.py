import csv
import datetime

from esp32_temperature_logger.cli import handle_line
from esp32_temperature_logger.daily_files import DailyFiles, csv_columns
from esp32_temperature_logger.readings import Reading

eastern_standard_time = datetime.timezone(datetime.timedelta(hours=-5))


def make_timestamp(day: int, hour: int, minute: int = 0) -> datetime.datetime:
    return datetime.datetime(2026, 11, day, hour, minute, tzinfo=eastern_standard_time)


def make_reading(uptime_ms: int) -> Reading:
    return Reading(
        uptime_ms=uptime_ms,
        temperature_c=21.456,
        relative_humidity_percent=45.2,
        pressure_hpa=1009.81,
    )


def read_csv_rows(path):
    with open(path, newline="") as csv_file:
        return list(csv.reader(csv_file))


def test_readings_go_under_a_header_in_the_day_folder(tmp_path):
    with DailyFiles(tmp_path) as daily_files:
        daily_files.write_reading(make_timestamp(19, 18, 0), make_reading(1000))
        daily_files.write_reading(make_timestamp(19, 18, 1), make_reading(61000))
    rows = read_csv_rows(tmp_path / "2026-11-19" / "readings.csv")
    assert rows == [
        csv_columns,
        ["2026-11-19T18:00:00-05:00", "1000", "21.46", "45.20", "1009.81"],
        ["2026-11-19T18:01:00-05:00", "61000", "21.46", "45.20", "1009.81"],
    ]


def test_a_new_day_starts_a_new_folder(tmp_path):
    with DailyFiles(tmp_path) as daily_files:
        daily_files.write_reading(make_timestamp(19, 23, 59), make_reading(1000))
        daily_files.write_reading(make_timestamp(20, 0, 0), make_reading(61000))
    first_day_rows = read_csv_rows(tmp_path / "2026-11-19" / "readings.csv")
    second_day_rows = read_csv_rows(tmp_path / "2026-11-20" / "readings.csv")
    assert [row[1] for row in first_day_rows[1:]] == ["1000"]
    assert second_day_rows[0] == csv_columns
    assert [row[1] for row in second_day_rows[1:]] == ["61000"]


def test_restarting_appends_without_a_second_header(tmp_path):
    with DailyFiles(tmp_path) as daily_files:
        daily_files.write_reading(make_timestamp(19, 18, 0), make_reading(1000))
    with DailyFiles(tmp_path) as daily_files:
        daily_files.write_reading(make_timestamp(19, 18, 5), make_reading(2000))
    rows = read_csv_rows(tmp_path / "2026-11-19" / "readings.csv")
    assert rows[0] == csv_columns
    assert [row[1] for row in rows[1:]] == ["1000", "2000"]


def test_status_and_unparseable_lines_go_to_the_status_log(tmp_path):
    timestamp = make_timestamp(19, 18, 0)
    with DailyFiles(tmp_path) as daily_files:
        handle_line(daily_files, timestamp, "# BME280 found at 0x77")
        handle_line(daily_files, timestamp, "garbage")
        handle_line(daily_files, timestamp, "")
    status_lines = (tmp_path / "2026-11-19" / "status.log").read_text().splitlines()
    assert status_lines[0] == "2026-11-19T18:00:00-05:00 firmware: BME280 found at 0x77"
    assert status_lines[1].startswith("2026-11-19T18:00:00-05:00 unparseable line (not JSON")
    assert len(status_lines) == 2
