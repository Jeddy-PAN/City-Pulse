from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
from typing import TYPE_CHECKING, Any
from uuid import UUID, uuid5, NAMESPACE_URL
import psycopg
from psycopg.types.json import Jsonb

if TYPE_CHECKING:
    from citypulse_analytics.jobs.anomaly import AnomalyRow
    from citypulse_analytics.jobs.daily_summary import DailySummaryRow
    from citypulse_analytics.jobs.uhi import UhiRow

_ANOMALY_NS = uuid5(NAMESPACE_URL, "https://citypulse.hk/mart/anomaly_event")


@dataclass(frozen=True, slots=True)
class ObservationRow:
    metric_id: str
    entity_id: str
    ts: datetime
    grain: str
    value: float
    attrs: dict[str, Any]


@dataclass(frozen=True, slots=True)
class AnalysisRunRecord:
    run_id: UUID
    job_name: str
    algo_version: str
    window_from: datetime
    window_to: datetime
    status: str
    summary: dict[str, Any]
    started_at: datetime
    finished_at: datetime | None
    error_message: str | None


def _utc(dt: datetime) -> datetime:
    if dt.tzinfo is None:
        return dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


def max_observation_ts(conn: psycopg.Connection[Any]) -> datetime | None:
    with conn.cursor() as cur:
        cur.execute("SELECT max(ts) FROM core.observation")
        row = cur.fetchone()
    if not row or row[0] is None:
        return None
    return _utc(row[0])


def fetch_observations(
    conn: psycopg.Connection[Any],
    window_from: datetime,
    window_to: datetime,
) -> list[ObservationRow]:
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT metric_id, entity_id, ts, grain, value, attrs
            FROM core.observation
            WHERE ts >= %s AND ts < %s
            ORDER BY ts ASC, entity_id ASC
            """,
            (_utc(window_from), _utc(window_to)),
        )
        rows = cur.fetchall()
    return [
        ObservationRow(
            metric_id=r[0],
            entity_id=r[1],
            ts=_utc(r[2]),
            grain=r[3],
            value=float(r[4]),
            attrs=dict(r[5]) if r[5] else {},
        )
        for r in rows
    ]


def create_run(
    conn: psycopg.Connection[Any],
    *,
    run_id: UUID,
    job_name: str,
    algo_version: str,
    window_from: datetime,
    window_to: datetime,
    params: dict[str, Any],
) -> None:
    with conn.cursor() as cur:
        cur.execute(
            """
            INSERT INTO mart.analysis_run (
                run_id, job_name, algo_version, window_from, window_to, status, params, summary
            ) VALUES (
                %s, %s, %s, %s, %s, 'running', %s, '{}'::jsonb
            )
            """,
            (run_id, job_name, algo_version, _utc(window_from), _utc(window_to), Jsonb(params)),
        )
    conn.commit()


def finish_run(
    conn: psycopg.Connection[Any],
    *,
    run_id: UUID,
    status: str,
    summary: dict[str, Any],
    error_message: str | None = None,
) -> None:
    with conn.cursor() as cur:
        cur.execute(
            """
            UPDATE mart.analysis_run
            SET status = %s,
                summary = %s,
                finished_at = now(),
                error_message = %s
            WHERE run_id = %s
            """,
            (status, Jsonb(summary), error_message, run_id),
        )
    conn.commit()


def list_runs(conn: psycopg.Connection[Any], limit: int = 10) -> list[AnalysisRunRecord]:
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT run_id, job_name, algo_version, window_from, window_to,
                   status, summary, started_at, finished_at, error_message
            FROM mart.analysis_run
            ORDER BY started_at DESC
            LIMIT %s
            """,
            (limit,),
        )
        rows = cur.fetchall()
    return [
        AnalysisRunRecord(
            run_id=r[0],
            job_name=r[1],
            algo_version=r[2],
            window_from=_utc(r[3]),
            window_to=_utc(r[4]),
            status=r[5],
            summary=dict(r[6]) if r[6] else {},
            started_at=_utc(r[7]),
            finished_at=_utc(r[8]) if r[8] else None,
            error_message=r[9],
        )
        for r in rows
    ]


def upsert_daily_summaries(
    conn: psycopg.Connection[Any],
    rows: list[DailySummaryRow],
    *,
    run_id: UUID,
    algo_version: str,
) -> int:
    if not rows:
        return 0
    ordered = sorted(rows, key=lambda r: (r.day_hkt, r.metric_id, r.entity_id))
    params = [
        (
            r.day_hkt,
            r.metric_id,
            r.entity_id,
            r.sample_count,
            r.mean_val,
            r.min_val,
            r.max_val,
            r.p50_val,
            r.stddev_val,
            run_id,
            algo_version,
        )
        for r in ordered
    ]
    with conn.cursor() as cur:
        cur.executemany(
            """
            INSERT INTO mart.station_daily_summary (
                day_hkt, metric_id, entity_id, sample_count,
                mean_val, min_val, max_val, p50_val, stddev_val,
                run_id, algo_version
            ) VALUES (
                %s, %s, %s, %s,
                %s, %s, %s, %s, %s,
                %s, %s
            )
            ON CONFLICT (day_hkt, metric_id, entity_id) DO UPDATE SET
                sample_count = EXCLUDED.sample_count,
                mean_val = EXCLUDED.mean_val,
                min_val = EXCLUDED.min_val,
                max_val = EXCLUDED.max_val,
                p50_val = EXCLUDED.p50_val,
                stddev_val = EXCLUDED.stddev_val,
                run_id = EXCLUDED.run_id,
                algo_version = EXCLUDED.algo_version,
                updated_at = now()
            """,
            params,
        )
    return len(ordered)


def upsert_uhi(
    conn: psycopg.Connection[Any],
    rows: list[UhiRow],
    *,
    run_id: UUID,
    algo_version: str,
) -> int:
    if not rows:
        return 0
    ordered = sorted(rows, key=lambda r: (r.ts, r.grain))
    params = [
        (
            _utc(r.ts),
            r.grain,
            r.urban_mean,
            r.rural_mean,
            r.uhi_delta,
            r.hottest_entity_id,
            r.hottest_val,
            r.coolest_entity_id,
            r.coolest_val,
            r.urban_count,
            r.rural_count,
            run_id,
            algo_version,
        )
        for r in ordered
    ]
    with conn.cursor() as cur:
        cur.executemany(
            """
            INSERT INTO mart.urban_heat_island (
                ts, grain, urban_mean, rural_mean, uhi_delta,
                hottest_entity_id, hottest_val, coolest_entity_id, coolest_val,
                urban_count, rural_count, run_id, algo_version
            ) VALUES (
                %s, %s, %s, %s, %s,
                %s, %s, %s, %s,
                %s, %s, %s, %s
            )
            ON CONFLICT (ts, grain) DO UPDATE SET
                urban_mean = EXCLUDED.urban_mean,
                rural_mean = EXCLUDED.rural_mean,
                uhi_delta = EXCLUDED.uhi_delta,
                hottest_entity_id = EXCLUDED.hottest_entity_id,
                hottest_val = EXCLUDED.hottest_val,
                coolest_entity_id = EXCLUDED.coolest_entity_id,
                coolest_val = EXCLUDED.coolest_val,
                urban_count = EXCLUDED.urban_count,
                rural_count = EXCLUDED.rural_count,
                run_id = EXCLUDED.run_id,
                algo_version = EXCLUDED.algo_version,
                updated_at = now()
            """,
            params,
        )
    return len(ordered)


def upsert_anomalies(
    conn: psycopg.Connection[Any],
    rows: list[AnomalyRow],
    *,
    run_id: UUID,
    algo_version: str,
) -> int:
    if not rows:
        return 0
    ordered = sorted(rows, key=lambda r: (r.metric_id, r.entity_id, r.ts, r.detector))
    params = [
        (
            uuid5(_ANOMALY_NS, f"{r.metric_id}|{r.entity_id}|{_utc(r.ts).isoformat()}|{r.detector}"),
            r.metric_id,
            r.entity_id,
            _utc(r.ts),
            r.detector,
            r.observed_val,
            r.baseline_val,
            r.z_score,
            r.severity,
            Jsonb(r.details),
            run_id,
            algo_version,
        )
        for r in ordered
    ]
    with conn.cursor() as cur:
        cur.executemany(
            """
            INSERT INTO mart.anomaly_event (
                event_id, metric_id, entity_id, ts, detector,
                observed_val, baseline_val, z_score, severity, details,
                run_id, algo_version
            ) VALUES (
                %s, %s, %s, %s, %s,
                %s, %s, %s, %s, %s,
                %s, %s
            )
            ON CONFLICT (metric_id, entity_id, ts, detector) DO UPDATE SET
                observed_val = EXCLUDED.observed_val,
                baseline_val = EXCLUDED.baseline_val,
                z_score = EXCLUDED.z_score,
                severity = EXCLUDED.severity,
                details = EXCLUDED.details,
                run_id = EXCLUDED.run_id,
                algo_version = EXCLUDED.algo_version,
                updated_at = now()
            """,
            params,
        )
    return len(ordered)
