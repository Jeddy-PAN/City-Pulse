from datetime import datetime, timezone
import pytest

from citypulse_analytics.db import ObservationRow
from citypulse_analytics.jobs.uhi import compute_uhi


def _temp(ts_iso: str, station: str, val: float, grain: str = "MIN_10") -> ObservationRow:
    return ObservationRow(
        metric_id="weather.temperature",
        entity_id=f"weather_station:{station}",
        ts=datetime.fromisoformat(ts_iso.replace("Z", "+00:00")).astimezone(timezone.utc),
        grain=grain,
        value=val,
        attrs={},
    )


def test_uhi_excludes_mountain_stations_from_groups_but_tracks_extremes() -> None:
    ts = "2026-12-16T18:00:00Z"  # 02:00 HKT
    rows = [
        # Urban (HK Park alias covered) -> mean = (20.0 + 21.0 + 22.0) / 3 = 21.0
        _temp(ts, "HK Observatory", 20.0),
        _temp(ts, "King's Park", 21.0),
        _temp(ts, "HK Park", 22.0),
        # Rural -> mean = (16.0 + 17.0 + 18.0) / 3 = 17.0
        _temp(ts, "Ta Kwu Ling", 16.0),
        _temp(ts, "Lau Fau Shan", 17.0),
        _temp(ts, "Shek Kong", 18.0),
        # Mountain station (excluded from urban/rural averages, included in territory min)
        _temp(ts, "Tai Mo Shan", 11.5),
        # Coastal hot station (included in territory max)
        _temp(ts, "Wong Chuk Hang", 23.4),
    ]

    out = compute_uhi(rows)
    assert len(out) == 1
    r = out[0]
    assert r.urban_count == 3
    assert r.rural_count == 3
    assert r.urban_mean == pytest.approx(21.0)
    assert r.rural_mean == pytest.approx(17.0)
    assert r.uhi_delta == pytest.approx(4.0)
    assert r.hottest_entity_id == "weather_station:Wong Chuk Hang"
    assert r.hottest_val == pytest.approx(23.4)
    assert r.coolest_entity_id == "weather_station:Tai Mo Shan"
    assert r.coolest_val == pytest.approx(11.5)


def test_uhi_skips_timestamps_with_insufficient_group_size() -> None:
    ts = "2026-12-16T18:00:00Z"
    rows = [
        _temp(ts, "HK Observatory", 20.0),
        _temp(ts, "King's Park", 21.0),
        # only 2 urban (<3)
        _temp(ts, "Ta Kwu Ling", 16.0),
        _temp(ts, "Lau Fau Shan", 17.0),
        _temp(ts, "Shek Kong", 18.0),
    ]
    assert compute_uhi(rows) == []
