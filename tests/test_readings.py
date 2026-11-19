from esp32_temperature_logger.readings import Reading, StatusMessage, UnparseableLine, parse_line


def test_reading_line_parses_into_a_reading():
    line = (
        '{"uptime_ms": 60012, "temperature_c": 21.43, '
        '"relative_humidity_percent": 45.20, "pressure_hpa": 1009.81}\r\n'
    )
    assert parse_line(line) == Reading(
        uptime_ms=60012,
        temperature_c=21.43,
        relative_humidity_percent=45.20,
        pressure_hpa=1009.81,
    )


def test_status_line_keeps_its_text_without_the_marker():
    assert parse_line("# BME280 found at 0x77\n") == StatusMessage("BME280 found at 0x77")


def test_blank_line_is_ignored():
    assert parse_line("\r\n") is None


def test_line_cut_in_half_is_unparseable():
    parsed_line = parse_line('ature_c": 21.43, "relative_humidity_percent": 45.20}')
    assert isinstance(parsed_line, UnparseableLine)
    assert parsed_line.reason.startswith("not JSON")


def test_missing_field_is_named():
    parsed_line = parse_line('{"uptime_ms": 1, "temperature_c": 21.0, "pressure_hpa": 1000.0}')
    assert isinstance(parsed_line, UnparseableLine)
    assert parsed_line.reason == "missing field relative_humidity_percent"


def test_json_that_is_not_an_object_is_unparseable():
    parsed_line = parse_line("[1, 2, 3]")
    assert isinstance(parsed_line, UnparseableLine)
    assert parsed_line.reason == "JSON is not an object"


def test_non_finite_measurement_is_unparseable():
    parsed_line = parse_line(
        '{"uptime_ms": 1, "temperature_c": NaN, '
        '"relative_humidity_percent": 40.0, "pressure_hpa": 1000.0}'
    )
    assert isinstance(parsed_line, UnparseableLine)
    assert parsed_line.reason == "non-finite measurement"


def test_bad_field_value_is_unparseable():
    parsed_line = parse_line(
        '{"uptime_ms": "soon", "temperature_c": 21.0, '
        '"relative_humidity_percent": 40.0, "pressure_hpa": 1000.0}'
    )
    assert isinstance(parsed_line, UnparseableLine)
    assert parsed_line.reason.startswith("bad field value")
