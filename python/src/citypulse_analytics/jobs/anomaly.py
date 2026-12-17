from __future__ import annotations

from collections import defaultdict, deque
from dataclasses import dataclass
from datetime import datetime, timedelta
import math
from typing import Any
import numpy as np

from citypulse_analytics.db import ObservationRow
from citypulse_analytics.jobs.uhi import station_short_name

MOUNTAIN_STATIONS: frozenset[str] = frozenset(
    {
        "Tai Mo Shan",
        "Ngong Ping",
        "Tate's Cairn",
        "The Peak",
    }
)

TEMPORAL_JUMP_THRESHOLDS: dict[str, tuple[float, float]] = {
    "weather.temperature": (3.0, 5.0),
    "weather.humidity": (20.0, 35.0),
    "weather.wind.speed": (15.0, 25.0),
    "weather.wind.gust": (20.0, 35.0),
    "weather.pressure": (3.0, 6.0),
    "weather.visibility": (15.0, 25.0),
}


@dataclass(frozen=True, slots=True)
class AnomalyRow:
    metric_id: str
    entity_id: str
    ts: datetime
    detector: str
    observed_val: float
    baseline_val: float
    z_score: float
    severity: str
    details: dict[str, Any]


def _in_window(ts: datetime, window_from: datetime | None, window_to: datetime | None) -> bool:
    if window_from is not None and ts < window_from:
        return False
    if window_to is not None and ts >= window_to:
        return False
    return True


def detect_spatial_mad(
    observations: list[ObservationRow],
    *,
    min_stations: int = 5,
    warning_z: float = 3.5,
    critical_z: float = 5.0,
    window_from: datetime | None = None,
    window_to: datetime | None = None,
) -> list[AnomalyRow]:
    """Detect spatial cross-section outliers per (metric_id, ts) using robust MAD z-score."""
    grouped: dict[tuple[str, datetime], list[ObservationRow]] = defaultdict(list)
    for obs in observations:
        if (
            obs.metric_id.startswith("weather.")
            and math.isfinite(obs.value)
            and _in_window(obs.ts, window_from, window_to)
        ):
            grouped[(obs.metric_id, obs.ts)].append(obs)

    events: list[AnomalyRow] = []
    for (metric_id, ts), rows in sorted(grouped.items()):
        if len(rows) < min_stations:
            continue
        arr = np.asarray([r.value for r in rows], dtype=float)
        median = float(np.median(arr))
        mad = float(np.median(np.abs(arr - median)))
        if mad < 1e-6:
            continue

        for obs in rows:
            z = 0.6745 * (obs.value - median) / mad
            abs_z = abs(z)
            if abs_z >= critical_z:
                severity = "critical"
            elif abs_z >= warning_z:
                severity = "warning"
            else:
                continue

            details: dict[str, Any] = {
                "median": round(median, 4),
                "mad": round(mad, 4),
                "station_count": len(rows),
            }
            if metric_id == "weather.temperature" and station_short_name(obs.entity_id) in MOUNTAIN_STATIONS:
                details["station_tag"] = "mountain"

            events.append(
                AnomalyRow(
                    metric_id=metric_id,
                    entity_id=obs.entity_id,
                    ts=ts,
                    detector="spatial_mad",
                    observed_val=obs.value,
                    baseline_val=median,
                    z_score=z,
                    severity=severity,
                    details=details,
                )
            )
    return events


def detect_temporal_jump(
    observations: list[ObservationRow],
    *,
    lookback_minutes: int = 60,
    min_history: int = 3,
    thresholds: dict[str, tuple[float, float]] | None = None,
    window_from: datetime | None = None,
    window_to: datetime | None = None,
) -> list[AnomalyRow]:
    """Detect sudden per-station jumps relative to the median of the preceding 60 minutes."""
    active_thresholds = thresholds if thresholds is not None else TEMPORAL_JUMP_THRESHOLDS
    lookback = timedelta(minutes=lookback_minutes)

    series_map: dict[tuple[str, str], list[ObservationRow]] = defaultdict(list)
    for obs in observations:
        if math.isfinite(obs.value) and obs.metric_id in active_thresholds:
            series_map[(obs.metric_id, obs.entity_id)].append(obs)

    events: list[AnomalyRow] = []
    for (metric_id, entity_id), rows in sorted(series_map.items()):
        warn_thresh, crit_thresh = active_thresholds[metric_id]
        ordered = sorted(rows, key=lambda r: r.ts)
        history: deque[ObservationRow] = deque()

        for obs in ordered:
            cutoff = obs.ts - lookback
            while history and history[0].ts < cutoff:
                history.popleft()

            prior_vals = [h.value for h in history if h.ts < obs.ts]
            if len(prior_vals) >= min_history and _in_window(obs.ts, window_from, window_to):
                baseline = float(np.median(prior_vals))
                delta = obs.value - baseline
                abs_delta = abs(delta)
                if abs_delta >= crit_thresh:
                    severity = "critical"
                elif abs_delta >= warn_thresh:
                    severity = "warning"
                else:
                    severity = None

                if severity is not None:
                    events.append(
                        AnomalyRow(
                            metric_id=metric_id,
                            entity_id=entity_id,
                            ts=obs.ts,
                            detector="temporal_jump",
                            observed_val=obs.value,
                            baseline_val=baseline,
                            z_score=delta / warn_thresh,
                            severity=severity,
                            details={
                                "delta": round(delta, 4),
                                "lookback_minutes": lookback_minutes,
                                "history_count": len(prior_vals),
                                "warning_threshold": warn_thresh,
                                "critical_threshold": crit_thresh,
                            },
                        )
                    )

            history.append(obs)

    return events


def compute_anomalies(
    observations: list[ObservationRow],
    *,
    window_from: datetime | None = None,
    window_to: datetime | None = None,
) -> list[AnomalyRow]:
    """Run both spatial MAD and temporal jump detectors."""
    spatial = detect_spatial_mad(observations, window_from=window_from, window_to=window_to)
    temporal = detect_temporal_jump(observations, window_from=window_from, window_to=window_to)
    return sorted(
        spatial + temporal,
        key=lambda e: (e.ts, e.metric_id, e.entity_id, e.detector),
    )
