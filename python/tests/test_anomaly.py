from datetime import datetime, timedelta, timezone
import pytest

from citypulse_analytics.db import ObservationRow
from citypulse_analytics.jobs.anomaly import (
    compute_anomalies,
    detect_spatial_mad,
    detect_temporal_jump,
)


def _obs(ts: datetime, metric: str, station: str, value: float) -> ObservationRow:
    return ObservationRow(
        metric_id=metric,
        entity_id=f"weather_station:{station}",
        ts=ts,
        grain="MIN_10",
        value=value,
        attrs={},
    )


def test_spatial_mad_detects_warning_critical_and_tags_mountain() -> None:
    ts = datetime(2026, 12, 16, 10, 0, tzinfo=timezone.utc)
    # Normal cluster around 20.0 with MAD = 0.5 -> z = 0.6745 * (x - 20.0) / 0.5
    # For critical (|z| >= 5.0): x - 20 <= -3.71 -> 14.0 gives z = -8.094
    # For warning (|z| >= 3.5): x - 20 >= 2.60 -> 23.0 gives z = 4.047
    rows = [
        _obs(ts, "weather.temperature", "HK Observatory", 20.0),
        _obs(ts, "weather.temperature", "Sha Tin", 19.5),
        _obs(ts, "weather.temperature", "Chek Lap Kok", 20.5),
        _obs(ts, "weather.temperature", "Kwun Tong", 19.5),
        _obs(ts, "weather.temperature", "Happy Valley", 20.5),
        _obs(ts, "weather.temperature", "Tai Mo Shan", 14.0),
        _obs(ts, "weather.temperature", "Wong Chuk Hang", 23.0),
    ]

    events = detect_spatial_mad(rows)
    by_entity = {e.entity_id: e for e in events}
    assert set(by_entity) == {"weather_station:Tai Mo Shan", "weather_station:Wong Chuk Hang"}

    tms = by_entity["weather_station:Tai Mo Shan"]
    assert tms.severity == "critical"
    assert tms.z_score < -5.0
    assert tms.details["station_tag"] == "mountain"
    assert tms.details["station_count"] == 7

    wch = by_entity["weather_station:Wong Chuk Hang"]
    assert wch.severity == "warning"
    assert 3.5 <= wch.z_score < 5.0
    assert "station_tag" not in wch.details


def test_spatial_mad_zero_mad_and_min_stations_guard() -> None:
    ts = datetime(2026, 12, 16, 10, 0, tzinfo=timezone.utc)
    # 5 stations all equal -> MAD = 0 -> skip safely
    equal_rows = [
        _obs(ts, "weather.humidity", f"Station {i}", 80.0)
        for i in range(5)
    ]
    assert detect_spatial_mad(equal_rows) == []

    # 4 stations (< min_stations=5) -> skip
    few_rows = [
        _obs(ts, "weather.temperature", "S1", 20.0),
        _obs(ts, "weather.temperature", "S2", 20.1),
        _obs(ts, "weather.temperature", "S3", 19.9),
        _obs(ts, "weather.temperature", "S4", 5.0),
    ]
    assert detect_spatial_mad(few_rows) == []


def test_temporal_jump_respects_60m_lookback_and_window_filter() -> None:
    t0 = datetime(2026, 12, 16, 0, 0, tzinfo=timezone.utc)
    # History inside lookback: 00:00, 00:10, 00:20 -> median = 20.0
    # At 00:30: jump to 23.5 (delta = +3.5 >= 3.0 -> warning)
    # At 00:40: jump to 26.0 (prior [20.0, 20.0, 20.0, 23.5] -> median = 20.0, delta = +6.0 >= 5.0 -> critical)
    rows = [
        _obs(t0, "weather.temperature", "Sha Tin", 20.0),
        _obs(t0 + timedelta(minutes=10), "weather.temperature", "Sha Tin", 20.1),
        _obs(t0 + timedelta(minutes=20), "weather.temperature", "Sha Tin", 19.9),
        _obs(t0 + timedelta(minutes=30), "weather.temperature", "Sha Tin", 23.5),
        _obs(t0 + timedelta(minutes=40), "weather.temperature", "Sha Tin", 26.0),
        # Wind speed jump: history 3 points ~10 km/h, then +16 -> warning
        _obs(t0, "weather.wind.speed", "Waglan Island", 10.0),
        _obs(t0 + timedelta(minutes=10), "weather.wind.speed", "Waglan Island", 10.0),
        _obs(t0 + timedelta(minutes=20), "weather.wind.speed", "Waglan Island", 11.0),
        _obs(t0 + timedelta(minutes=30), "weather.wind.speed", "Waglan Island", 27.0),
    ]

    all_events = detect_temporal_jump(rows)
    assert len(all_events) == 3
    assert all_events[0].severity == "warning"
    assert all_events[0].details["delta"] == pytest.approx(3.5)
    assert all_events[1].severity == "critical"
    assert all_events[2].metric_id == "weather.wind.speed"
    assert all_events[2].severity == "warning"

    # Window filter: exclude 00:30, keep only 00:40 while still using 00:00..00:30 as lookback
    filtered = compute_anomalies(
        rows,
        window_from=t0 + timedelta(minutes=35),
        window_to=t0 + timedelta(minutes=50),
    )
    assert len(filtered) == 1
    assert filtered[0].detector == "temporal_jump"
    assert filtered[0].ts == t0 + timedelta(minutes=40)
    assert filtered[0].severity == "critical"
