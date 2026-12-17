from __future__ import annotations

from collections import defaultdict
from dataclasses import dataclass
from datetime import datetime
import math
import numpy as np

from citypulse_analytics.db import ObservationRow

URBAN_STATIONS: frozenset[str] = frozenset(
    {
        "HK Observatory",
        "Hong Kong Observatory",
        "King's Park",
        "Sham Shui Po",
        "Kwun Tong",
        "Kowloon City",
        "Wong Tai Sin",
        "Happy Valley",
        "HK Park",
        "Hong Kong Park",
    }
)

RURAL_STATIONS: frozenset[str] = frozenset(
    {
        "Ta Kwu Ling",
        "Lau Fau Shan",
        "Shek Kong",
        "Wetland Park",
        "Tai Lung",
        "Pak Tam Chung",
        "Sai Kung",
    }
)


@dataclass(frozen=True, slots=True)
class UhiRow:
    ts: datetime
    grain: str
    urban_mean: float
    rural_mean: float
    uhi_delta: float
    hottest_entity_id: str
    hottest_val: float
    coolest_entity_id: str
    coolest_val: float
    urban_count: int
    rural_count: int


def station_short_name(entity_id: str) -> str:
    idx = entity_id.find(":")
    return entity_id[idx + 1 :] if idx >= 0 else entity_id


def compute_uhi(
    observations: list[ObservationRow],
    *,
    grain: str = "MIN_10",
    min_group_size: int = 3,
) -> list[UhiRow]:
    """Compute Hong Kong Urban Heat Island delta between low-elevation urban and rural stations."""
    by_ts: dict[datetime, list[ObservationRow]] = defaultdict(list)
    for obs in observations:
        if obs.metric_id == "weather.temperature" and obs.grain == grain and math.isfinite(obs.value):
            by_ts[obs.ts].append(obs)

    results: list[UhiRow] = []
    for ts in sorted(by_ts):
        rows = by_ts[ts]
        urban_vals: list[float] = []
        rural_vals: list[float] = []
        for r in rows:
            name = station_short_name(r.entity_id)
            if name in URBAN_STATIONS:
                urban_vals.append(r.value)
            elif name in RURAL_STATIONS:
                rural_vals.append(r.value)

        if len(urban_vals) < min_group_size or len(rural_vals) < min_group_size:
            continue

        urban_mean = float(np.mean(urban_vals))
        rural_mean = float(np.mean(rural_vals))
        hottest = max(rows, key=lambda r: (r.value, r.entity_id))
        coolest = min(rows, key=lambda r: (r.value, r.entity_id))

        results.append(
            UhiRow(
                ts=ts,
                grain=grain,
                urban_mean=urban_mean,
                rural_mean=rural_mean,
                uhi_delta=urban_mean - rural_mean,
                hottest_entity_id=hottest.entity_id,
                hottest_val=hottest.value,
                coolest_entity_id=coolest.entity_id,
                coolest_val=coolest.value,
                urban_count=len(urban_vals),
                rural_count=len(rural_vals),
            )
        )
    return results
