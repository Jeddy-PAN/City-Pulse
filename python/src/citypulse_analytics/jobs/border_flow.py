from __future__ import annotations

from collections import defaultdict, deque
from dataclasses import dataclass
from datetime import date, timedelta
import math
from typing import Any
from zoneinfo import ZoneInfo

from citypulse_analytics.db import DailyWeatherFeature, ObservationRow

HKT = ZoneInfo("Asia/Hong_Kong")

HUANGGANG_ENTITY_ID = "control_point:Huanggang"
AIRPORT_ENTITY_ID = "control_point:Airport"
HUANGGANG_UPGRADE_DATE = date(2026, 10, 12)
HUANGGANG_BEFORE_START = HUANGGANG_UPGRADE_DATE - timedelta(days=60)

HOT_TEMP_C = 33.0
WINDY_GUST_KMH = 63.0
LOW_VISIBILITY_KM = 3.0


@dataclass(frozen=True, slots=True)
class BorderDailyFlowRow:
    day_hkt: date
    day_type: str
    active_ports: int
    arrival_total: int
    departure_total: int
    net_flow: int
    total_traffic: int
    hk_residents_total: int
    mainland_visitors_total: int
    other_visitors_total: int
    rolling_7d_total: float | None
    top_port_entity_id: str
    top_port_total: int
    weather_mean_temp: float | None
    weather_max_temp: float | None
    weather_max_gust: float | None
    weather_min_visibility: float | None
    weather_flag: str


@dataclass(frozen=True, slots=True)
class BorderSummaryMetricRow:
    summary_key: str
    as_of_day_hkt: date
    payload: dict[str, Any]


def classify_weather_flag(feat: DailyWeatherFeature | None) -> str:
    if feat is None or (
        feat.mean_temp is None
        and feat.max_temp is None
        and feat.max_gust is None
        and feat.min_visibility is None
    ):
        return "unknown"

    hits: list[str] = []
    if feat.max_temp is not None and feat.max_temp >= HOT_TEMP_C:
        hits.append("hot")
    if feat.max_gust is not None and feat.max_gust >= WINDY_GUST_KMH:
        hits.append("windy")
    if feat.min_visibility is not None and feat.min_visibility <= LOW_VISIBILITY_KM:
        hits.append("low_vis")

    if len(hits) >= 2:
        return "adverse"
    if len(hits) == 1:
        return hits[0]
    return "normal"


def _pct_delta(after: float | None, before: float | None) -> float | None:
    if after is None or before is None or before <= 0:
        return None
    return round(((after - before) / before) * 100.0, 2)


def _mean(values: list[int | float]) -> float | None:
    if not values:
        return None
    return round(sum(values) / len(values), 1)


def compute_border_flow(
    observations: list[ObservationRow],
    weather_by_day: dict[date, DailyWeatherFeature],
) -> tuple[list[BorderDailyFlowRow], list[BorderSummaryMetricRow]]:
    """Aggregate daily border passenger flow and cross-domain weather impact metrics."""
    day_ports: dict[date, dict[str, dict[str, int]]] = defaultdict(
        lambda: defaultdict(
            lambda: {
                "arrival_total": 0,
                "departure_total": 0,
                "hk_residents": 0,
                "mainland_visitors": 0,
                "other_visitors": 0,
            }
        )
    )

    for obs in observations:
        if not obs.metric_id.startswith("border.passengers.") or not math.isfinite(obs.value):
            continue
        day_hkt = obs.ts.astimezone(HKT).date()
        bucket = day_ports[day_hkt][obs.entity_id]
        val = int(round(obs.value))
        match obs.metric_id:
            case "border.passengers.arrival.total":
                bucket["arrival_total"] += val
            case "border.passengers.departure.total":
                bucket["departure_total"] += val
            case "border.passengers.arrival.hk_residents" | "border.passengers.departure.hk_residents":
                bucket["hk_residents"] += val
            case "border.passengers.arrival.mainland_visitors" | "border.passengers.departure.mainland_visitors":
                bucket["mainland_visitors"] += val
            case "border.passengers.arrival.other_visitors" | "border.passengers.departure.other_visitors":
                bucket["other_visitors"] += val
            case _:
                continue

    daily_rows: list[BorderDailyFlowRow] = []
    rolling_window: deque[int] = deque(maxlen=7)
    airport_by_day: dict[date, int] = {}
    huanggang_by_day: dict[date, dict[str, int]] = {}

    for day_hkt in sorted(day_ports):
        ports = day_ports[day_hkt]
        port_totals = {
            entity_id: counts["arrival_total"] + counts["departure_total"]
            for entity_id, counts in ports.items()
        }
        active_ports = sum(1 for total in port_totals.values() if total > 0)
        if active_ports <= 0:
            continue

        arrival_total = sum(c["arrival_total"] for c in ports.values())
        departure_total = sum(c["departure_total"] for c in ports.values())
        net_flow = arrival_total - departure_total
        total_traffic = arrival_total + departure_total
        hk_total = sum(c["hk_residents"] for c in ports.values())
        ml_total = sum(c["mainland_visitors"] for c in ports.values())
        ot_total = sum(c["other_visitors"] for c in ports.values())

        rolling_window.append(total_traffic)
        rolling_7d = round(sum(rolling_window) / len(rolling_window), 2)

        top_port_entity_id, top_port_total = min(
            port_totals.items(),
            key=lambda kv: (-kv[1], kv[0]),
        )

        if AIRPORT_ENTITY_ID in port_totals:
            airport_by_day[day_hkt] = port_totals[AIRPORT_ENTITY_ID]
        if HUANGGANG_ENTITY_ID in ports:
            hg = ports[HUANGGANG_ENTITY_ID]
            hg_total = hg["arrival_total"] + hg["departure_total"]
            if hg_total > 0 or hg["hk_residents"] > 0 or hg["mainland_visitors"] > 0:
                huanggang_by_day[day_hkt] = {
                    "total": hg_total,
                    "hk_residents": hg["hk_residents"],
                    "mainland_visitors": hg["mainland_visitors"],
                    "other_visitors": hg["other_visitors"],
                }

        feat = weather_by_day.get(day_hkt)
        flag = classify_weather_flag(feat)
        daily_rows.append(
            BorderDailyFlowRow(
                day_hkt=day_hkt,
                day_type="weekend" if day_hkt.weekday() >= 5 else "weekday",
                active_ports=active_ports,
                arrival_total=arrival_total,
                departure_total=departure_total,
                net_flow=net_flow,
                total_traffic=total_traffic,
                hk_residents_total=hk_total,
                mainland_visitors_total=ml_total,
                other_visitors_total=ot_total,
                rolling_7d_total=rolling_7d,
                top_port_entity_id=top_port_entity_id,
                top_port_total=top_port_total,
                weather_mean_temp=round(feat.mean_temp, 2) if feat and feat.mean_temp is not None else None,
                weather_max_temp=round(feat.max_temp, 2) if feat and feat.max_temp is not None else None,
                weather_max_gust=round(feat.max_gust, 2) if feat and feat.max_gust is not None else None,
                weather_min_visibility=round(feat.min_visibility, 2) if feat and feat.min_visibility is not None else None,
                weather_flag=flag,
            )
        )

    if not daily_rows:
        return [], []

    as_of_day = daily_rows[-1].day_hkt
    summaries = [
        _build_weekday_vs_weekend_summary(daily_rows, as_of_day),
        _build_huanggang_upgrade_summary(huanggang_by_day, as_of_day),
        _build_weather_impact_summary(daily_rows, airport_by_day, as_of_day),
    ]
    return daily_rows, summaries


def _build_weekday_vs_weekend_summary(
    daily_rows: list[BorderDailyFlowRow],
    as_of_day: date,
) -> BorderSummaryMetricRow:
    recent_90 = daily_rows[-90:]
    weekdays = [r for r in recent_90 if r.day_type == "weekday"]
    weekends = [r for r in recent_90 if r.day_type == "weekend"]

    def _stats(rows: list[BorderDailyFlowRow]) -> dict[str, Any]:
        return {
            "days": len(rows),
            "avg_total": _mean([r.total_traffic for r in rows]),
            "avg_arrival": _mean([r.arrival_total for r in rows]),
            "avg_departure": _mean([r.departure_total for r in rows]),
            "avg_net_flow": _mean([r.net_flow for r in rows]),
        }

    wd_stats = _stats(weekdays)
    we_stats = _stats(weekends)
    payload: dict[str, Any] = {
        "window_days": len(recent_90),
        "from_day": recent_90[0].day_hkt.isoformat(),
        "to_day": recent_90[-1].day_hkt.isoformat(),
        "weekday": wd_stats,
        "weekend": we_stats,
        "weekend_uplift_pct": _pct_delta(we_stats["avg_total"], wd_stats["avg_total"]),
    }
    return BorderSummaryMetricRow(
        summary_key="weekday_vs_weekend_90d",
        as_of_day_hkt=as_of_day,
        payload=payload,
    )


def _build_huanggang_upgrade_summary(
    huanggang_by_day: dict[date, dict[str, int]],
    as_of_day: date,
) -> BorderSummaryMetricRow:
    before_rows = [
        vals
        for d, vals in sorted(huanggang_by_day.items())
        if HUANGGANG_BEFORE_START <= d < HUANGGANG_UPGRADE_DATE
    ]
    after_rows = [
        vals
        for d, vals in sorted(huanggang_by_day.items())
        if d >= HUANGGANG_UPGRADE_DATE
    ]

    def _period(rows: list[dict[str, int]]) -> dict[str, Any]:
        return {
            "days": len(rows),
            "avg_total": _mean([r["total"] for r in rows]),
            "avg_hk_residents": _mean([r["hk_residents"] for r in rows]),
            "avg_mainland_visitors": _mean([r["mainland_visitors"] for r in rows]),
            "avg_other_visitors": _mean([r["other_visitors"] for r in rows]),
        }

    before_stats = _period(before_rows)
    after_stats = _period(after_rows)
    after_dates = [d for d in sorted(huanggang_by_day) if d >= HUANGGANG_UPGRADE_DATE]
    payload: dict[str, Any] = {
        "entity_id": HUANGGANG_ENTITY_ID,
        "upgrade_date": HUANGGANG_UPGRADE_DATE.isoformat(),
        "before_start": HUANGGANG_BEFORE_START.isoformat(),
        "after_end": after_dates[-1].isoformat() if after_dates else None,
        "before": before_stats,
        "after": after_stats,
        "pct_change": _pct_delta(after_stats["avg_total"], before_stats["avg_total"]),
        "hk_residents_pct_change": _pct_delta(
            after_stats["avg_hk_residents"], before_stats["avg_hk_residents"]
        ),
        "mainland_visitors_pct_change": _pct_delta(
            after_stats["avg_mainland_visitors"], before_stats["avg_mainland_visitors"]
        ),
    }
    return BorderSummaryMetricRow(
        summary_key="huanggang_upgrade",
        as_of_day_hkt=as_of_day,
        payload=payload,
    )


def _build_weather_impact_summary(
    daily_rows: list[BorderDailyFlowRow],
    airport_by_day: dict[date, int],
    as_of_day: date,
) -> BorderSummaryMetricRow:
    overlap_rows = [r for r in daily_rows if r.weather_flag != "unknown"]
    normal_rows = [r for r in overlap_rows if r.weather_flag == "normal"]
    adverse_rows = [r for r in overlap_rows if r.weather_flag != "normal"]

    by_flag_grouped: dict[str, list[BorderDailyFlowRow]] = defaultdict(list)
    for row in overlap_rows:
        by_flag_grouped[row.weather_flag].append(row)

    by_flag: dict[str, dict[str, Any]] = {}
    for flag, rows in sorted(by_flag_grouped.items()):
        ap_vals = [airport_by_day[r.day_hkt] for r in rows if r.day_hkt in airport_by_day]
        by_flag[flag] = {
            "days": len(rows),
            "avg_total": _mean([r.total_traffic for r in rows]),
            "avg_airport": _mean(ap_vals),
        }

    normal_avg_total = _mean([r.total_traffic for r in normal_rows])
    adverse_avg_total = _mean([r.total_traffic for r in adverse_rows])
    normal_ap_avg = _mean(
        [airport_by_day[r.day_hkt] for r in normal_rows if r.day_hkt in airport_by_day]
    )
    adverse_ap_avg = _mean(
        [airport_by_day[r.day_hkt] for r in adverse_rows if r.day_hkt in airport_by_day]
    )

    payload: dict[str, Any] = {
        "overlap_days": len(overlap_rows),
        "normal_days": len(normal_rows),
        "adverse_days": len(adverse_rows),
        "normal_avg_total": normal_avg_total,
        "adverse_avg_total": adverse_avg_total,
        "delta_pct": _pct_delta(adverse_avg_total, normal_avg_total),
        "normal_avg_airport": normal_ap_avg,
        "adverse_avg_airport": adverse_ap_avg,
        "airport_delta_pct": _pct_delta(adverse_ap_avg, normal_ap_avg),
        "thresholds": {
            "hot_max_temp_c": HOT_TEMP_C,
            "windy_max_gust_kmh": WINDY_GUST_KMH,
            "low_visibility_min_km": LOW_VISIBILITY_KM,
        },
        "by_flag": by_flag,
    }
    return BorderSummaryMetricRow(
        summary_key="weather_impact",
        as_of_day_hkt=as_of_day,
        payload=payload,
    )
