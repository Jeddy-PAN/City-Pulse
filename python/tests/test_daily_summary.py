from datetime import date, datetime, timezone
import math
import pytest

from citypulse_analytics.db import ObservationRow
from citypulse_analytics.jobs.daily_summary import compute_daily_summaries


def _obs(ts_iso: str, value: float, metric: str = "weather.temperature", entity: str = "weather_station:HK Observatory") -> ObservationRow:
    return ObservationRow(
        metric_id=metric,
        entity_id=entity,
        ts=datetime.fromisoformat(ts_iso.replace("Z", "+00:00")),
        grain="MIN_10",
        value=value,
        attrs={},
    )


def test_hkt_midnight_splitting_and_stats() -> None:
    # 2026-12-15T15:50Z is 2026-12-15 23:50 HKT (belongs to 2026-12-15)
    # 2026-12-15T16:00Z is 2026-12-16 00:00 HKT (belongs to 2026-12-16)
    # 2026-12-15T16:10Z is 2026-12-16 00:10 HKT (belongs to 2026-12-16)
    rows = [
        _obs("2026-12-15T15:50:00Z", 20.0),
        _obs("2026-12-15T16:00:00Z", 18.0),
        _obs("2026-12-15T16:10:00Z", 22.0),
        _obs("2026-12-15T16:20:00Z", 20.0),
    ]

    out = compute_daily_summaries(rows)
    assert len(out) == 2

    dec15, dec16 = out[0], out[1]
    assert dec15.day_hkt == date(2026, 12, 15)
    assert dec15.sample_count == 1
    assert dec15.mean_val == pytest.approx(20.0)
    assert dec15.min_val == pytest.approx(20.0)
    assert dec15.max_val == pytest.approx(20.0)
    assert dec15.p50_val == pytest.approx(20.0)
    assert dec15.stddev_val is None

    assert dec16.day_hkt == date(2026, 12, 16)
    assert dec16.sample_count == 3
    assert dec16.mean_val == pytest.approx(20.0)
    assert dec16.min_val == pytest.approx(18.0)
    assert dec16.max_val == pytest.approx(22.0)
    assert dec16.p50_val == pytest.approx(20.0)
    assert dec16.stddev_val == pytest.approx(2.0)


def test_skips_non_finite_and_handles_empty() -> None:
    assert compute_daily_summaries([]) == []

    rows = [
        _obs("2026-12-16T00:00:00Z", math.nan),
        _obs("2026-12-16T00:10:00Z", math.inf),
        _obs("2026-12-16T00:20:00Z", 21.5),
    ]
    out = compute_daily_summaries(rows)
    assert len(out) == 1
    assert out[0].sample_count == 1
    assert out[0].mean_val == pytest.approx(21.5)
    assert out[0].stddev_val is None
