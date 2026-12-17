from __future__ import annotations

from collections import defaultdict
from dataclasses import dataclass
from datetime import date
import math
from zoneinfo import ZoneInfo
import numpy as np

from citypulse_analytics.db import ObservationRow

HKT = ZoneInfo("Asia/Hong_Kong")


@dataclass(frozen=True, slots=True)
class DailySummaryRow:
    day_hkt: date
    metric_id: str
    entity_id: str
    sample_count: int
    mean_val: float
    min_val: float
    max_val: float
    p50_val: float
    stddev_val: float | None


def compute_daily_summaries(observations: list[ObservationRow]) -> list[DailySummaryRow]:
    """Aggregate observations by HKT calendar day, metric_id, and entity_id."""
    grouped: dict[tuple[date, str, str], list[float]] = defaultdict(list)
    for obs in observations:
        if not obs.metric_id.startswith("weather.") or not math.isfinite(obs.value):
            continue
        day_hkt = obs.ts.astimezone(HKT).date()
        grouped[(day_hkt, obs.metric_id, obs.entity_id)].append(obs.value)

    results: list[DailySummaryRow] = []
    for (day_hkt, metric_id, entity_id), vals in sorted(grouped.items()):
        arr = np.asarray(vals, dtype=float)
        stddev_val = float(np.std(arr, ddof=1)) if arr.size > 1 else None
        results.append(
            DailySummaryRow(
                day_hkt=day_hkt,
                metric_id=metric_id,
                entity_id=entity_id,
                sample_count=int(arr.size),
                mean_val=float(np.mean(arr)),
                min_val=float(np.min(arr)),
                max_val=float(np.max(arr)),
                p50_val=float(np.median(arr)),
                stddev_val=stddev_val,
            )
        )
    return results
