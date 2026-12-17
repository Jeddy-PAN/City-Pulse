from __future__ import annotations

from datetime import date, datetime, timedelta, timezone
from zoneinfo import ZoneInfo
import pytest

from citypulse_analytics.db import DailyWeatherFeature, ObservationRow
from citypulse_analytics.jobs.anomaly import compute_anomalies
from citypulse_analytics.jobs.border_flow import (
    classify_weather_flag,
    compute_border_flow,
)
from citypulse_analytics.jobs.daily_summary import compute_daily_summaries

HKT = ZoneInfo("Asia/Hong_Kong")


def _border_day_obs(
    day: date,
    entity_id: str,
    arr_total: int,
    dep_total: int,
    *,
    arr_hk: int = 0,
    arr_ml: int = 0,
    arr_ot: int = 0,
    dep_hk: int = 0,
    dep_ml: int = 0,
    dep_ot: int = 0,
) -> list[ObservationRow]:
    ts = datetime(day.year, day.month, day.day, 0, 0, tzinfo=HKT).astimezone(timezone.utc)
    pairs = [
        ("border.passengers.arrival.total", arr_total),
        ("border.passengers.departure.total", dep_total),
        ("border.passengers.arrival.hk_residents", arr_hk),
        ("border.passengers.arrival.mainland_visitors", arr_ml),
        ("border.passengers.arrival.other_visitors", arr_ot),
        ("border.passengers.departure.hk_residents", dep_hk),
        ("border.passengers.departure.mainland_visitors", dep_ml),
        ("border.passengers.departure.other_visitors", dep_ot),
    ]
    return [
        ObservationRow(
            metric_id=m,
            entity_id=entity_id,
            ts=ts,
            grain="DAY",
            value=float(v),
            attrs={},
        )
        for m, v in pairs
    ]


def test_classify_weather_flag_covers_all_six_states() -> None:
    d = date(2026, 8, 1)
    assert classify_weather_flag(None) == "unknown"
    assert classify_weather_flag(DailyWeatherFeature(d, None, None, None, None)) == "unknown"
    assert classify_weather_flag(DailyWeatherFeature(d, 26.0, 31.2, 40.0, 10.0)) == "normal"
    assert classify_weather_flag(DailyWeatherFeature(d, 30.0, 33.0, 30.0, 8.0)) == "hot"
    assert classify_weather_flag(DailyWeatherFeature(d, 24.0, 27.0, 63.0, 8.0)) == "windy"
    assert classify_weather_flag(DailyWeatherFeature(d, 22.0, 25.0, 25.0, 3.0)) == "low_vis"
    assert classify_weather_flag(DailyWeatherFeature(d, 31.0, 34.1, 72.0, 5.0)) == "adverse"


def test_compute_border_flow_rolling_weekday_weekend_huanggang_and_weather() -> None:
    obs: list[ObservationRow] = []
    # Build 10 continuous days spanning weekday & weekend (2026-10-06 Tue .. 2026-10-15 Thu)
    # 2026-10-10 Sat & 2026-10-11 Sun are weekend; 2026-10-12 is Huanggang upgrade date
    start = date(2026, 10, 6)
    for idx in range(10):
        d = start + timedelta(days=idx)
        is_wknd = d.weekday() >= 5
        lw_arr = 60_000 if is_wknd else 40_000
        lw_dep = 62_000 if is_wknd else 41_000
        obs.extend(_border_day_obs(d, "control_point:Lo Wu", lw_arr, lw_dep))

        ap_arr = 30_000
        ap_dep = 28_000
        obs.extend(_border_day_obs(d, "control_point:Airport", ap_arr, ap_dep))

        after = d >= date(2026, 10, 12)
        hg_arr = 30_000 if after else 20_000
        hg_dep = 30_000 if after else 20_000
        obs.extend(
            _border_day_obs(
                d,
                "control_point:Huanggang",
                hg_arr,
                hg_dep,
                arr_hk=18_000 if after else 10_000,
                arr_ml=11_000 if after else 9_000,
                arr_ot=1_000,
                dep_hk=18_000 if after else 10_000,
                dep_ml=11_000 if after else 9_000,
                dep_ot=1_000,
            )
        )

    weather = {
        date(2026, 10, 14): DailyWeatherFeature(date(2026, 10, 14), 22.0, 25.0, 28.0, 10.0),
        date(2026, 10, 15): DailyWeatherFeature(date(2026, 10, 15), 29.5, 33.8, 70.0, 8.0),
    }

    daily, summaries = compute_border_flow(obs, weather)
    assert len(daily) == 10

    # Day 0: 2026-10-06 (Tue) -> Lo Wu 81,000 + Airport 58,000 + Huanggang 40,000 = 179,000
    d0 = daily[0]
    assert d0.day_hkt == date(2026, 10, 6)
    assert d0.day_type == "weekday"
    assert d0.active_ports == 3
    assert d0.total_traffic == 179_000
    assert d0.rolling_7d_total == pytest.approx(179_000.0)
    assert d0.top_port_entity_id == "control_point:Lo Wu"
    assert d0.top_port_total == 81_000
    assert d0.weather_flag == "unknown"

    # Saturday 2026-10-10 (idx=4): weekend
    assert daily[4].day_type == "weekend"
    assert daily[5].day_type == "weekend"

    # Rolling 7-day average at idx=7 (covers idx=1..7: totals 179k,179k,179k,220k,220k,199k,199k)
    expected_r7 = sum(r.total_traffic for r in daily[1:8]) / 7.0
    assert daily[7].rolling_7d_total == pytest.approx(round(expected_r7, 2))

    # Weather flags on overlapping days
    assert daily[8].weather_flag == "normal"
    assert daily[9].weather_flag == "adverse"

    by_key = {s.summary_key: s.payload for s in summaries}
    assert set(by_key) == {"weekday_vs_weekend_90d", "huanggang_upgrade", "weather_impact"}

    rhythm = by_key["weekday_vs_weekend_90d"]
    assert rhythm["weekday"]["days"] == 8
    assert rhythm["weekend"]["days"] == 2
    assert rhythm["weekend_uplift_pct"] > 0

    hg = by_key["huanggang_upgrade"]
    assert hg["before"]["days"] == 6
    assert hg["after"]["days"] == 4
    assert hg["before"]["avg_total"] == pytest.approx(40_000.0)
    assert hg["after"]["avg_total"] == pytest.approx(60_000.0)
    assert hg["pct_change"] == pytest.approx(50.0)

    wi = by_key["weather_impact"]
    assert wi["overlap_days"] == 2
    assert wi["normal_days"] == 1
    assert wi["adverse_days"] == 1
    assert wi["by_flag"]["adverse"]["avg_airport"] == pytest.approx(58_000.0)


def test_weather_impact_handles_zero_overlap_and_zero_adverse_gracefully() -> None:
    d1 = date(2026, 12, 15)
    d2 = date(2026, 12, 16)
    obs = _border_day_obs(d1, "control_point:Airport", 30_000, 30_000) + _border_day_obs(
        d2, "control_point:Airport", 32_000, 31_000
    )

    _, no_overlap_summaries = compute_border_flow(obs, {})
    wi_empty = {s.summary_key: s.payload for s in no_overlap_summaries}["weather_impact"]
    assert wi_empty["overlap_days"] == 0
    assert wi_empty["adverse_days"] == 0
    assert wi_empty["delta_pct"] is None
    assert wi_empty["airport_delta_pct"] is None

    normal_weather = {
        d1: DailyWeatherFeature(d1, 20.0, 22.0, 25.0, 10.0),
        d2: DailyWeatherFeature(d2, 20.5, 22.5, 24.0, 10.0),
    }
    _, normal_only_summaries = compute_border_flow(obs, normal_weather)
    wi_normal = {s.summary_key: s.payload for s in normal_only_summaries}["weather_impact"]
    assert wi_normal["overlap_days"] == 2
    assert wi_normal["normal_days"] == 2
    assert wi_normal["adverse_days"] == 0
    assert wi_normal["normal_avg_total"] == pytest.approx(61_500.0)
    assert wi_normal["delta_pct"] is None


def test_weather_jobs_ignore_border_observations() -> None:
    ts = datetime(2026, 12, 16, 0, 0, tzinfo=timezone.utc)
    mixed = [
        ObservationRow("weather.temperature", "weather_station:HK Observatory", ts, "MIN_10", 20.0, {}),
        ObservationRow("weather.temperature", "weather_station:Sha Tin", ts, "MIN_10", 19.8, {}),
        ObservationRow("weather.temperature", "weather_station:Chek Lap Kok", ts, "MIN_10", 20.2, {}),
        ObservationRow("weather.temperature", "weather_station:Ta Kwu Ling", ts, "MIN_10", 19.5, {}),
        ObservationRow("weather.temperature", "weather_station:Happy Valley", ts, "MIN_10", 20.4, {}),
        ObservationRow("weather.temperature", "weather_station:Tai Mo Shan", ts, "MIN_10", 10.0, {}),
        ObservationRow("border.passengers.arrival.total", "control_point:Lo Wu", ts, "DAY", 85_000.0, {}),
    ]

    daily = compute_daily_summaries(mixed)
    assert all(r.metric_id.startswith("weather.") for r in daily)

    anomalies = compute_anomalies(mixed)
    assert all(e.metric_id.startswith("weather.") for e in anomalies)
