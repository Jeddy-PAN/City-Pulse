from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone
from typing import TYPE_CHECKING, Any
from uuid import UUID, uuid5, NAMESPACE_URL
from zoneinfo import ZoneInfo
import psycopg
from psycopg.types.json import Jsonb

if TYPE_CHECKING:
    from citypulse_analytics.jobs.anomaly import AnomalyRow
    from citypulse_analytics.jobs.border_flow import BorderDailyFlowRow, BorderSummaryMetricRow
    from citypulse_analytics.jobs.daily_summary import DailySummaryRow
    from citypulse_analytics.jobs.uhi import UhiRow

_ANOMALY_NS = uuid5(NAMESPACE_URL, "https://citypulse.hk/mart/anomaly_event")
_HKT = ZoneInfo("Asia/Hong_Kong")


@dataclass(frozen=True, slots=True)
class ObservationRow:
    metric_id: str
    entity_id: str
    ts: datetime
    grain: str
    value: float
    attrs: dict[str, Any]


@dataclass(frozen=True, slots=True)
class DailyWeatherFeature:
    day_hkt: date
    mean_temp: float | None
    max_temp: float | None
    max_gust: float | None
    min_visibility: float | None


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


def max_observation_ts(
    conn: psycopg.Connection[Any],
    *,
    metric_prefix: str | None = None,
) -> datetime | None:
    with conn.cursor() as cur:
        if metric_prefix:
            cur.execute(
                "SELECT max(ts) FROM core.observation WHERE metric_id LIKE %s",
                (f"{metric_prefix}%",),
            )
        else:
            cur.execute("SELECT max(ts) FROM core.observation")
        row = cur.fetchone()
    if not row or row[0] is None:
        return None
    return _utc(row[0])


def fetch_observations(
    conn: psycopg.Connection[Any],
    window_from: datetime,
    window_to: datetime,
    *,
    metric_prefix: str | None = None,
    grain: str | None = None,
) -> list[ObservationRow]:
    clauses = ["ts >= %s", "ts < %s"]
    params: list[Any] = [_utc(window_from), _utc(window_to)]
    if metric_prefix:
        clauses.append("metric_id LIKE %s")
        params.append(f"{metric_prefix}%")
    if grain:
        clauses.append("grain = %s")
        params.append(grain)
    where_sql = " AND ".join(clauses)
    with conn.cursor() as cur:
        cur.execute(
            f"""
            SELECT metric_id, entity_id, ts, grain, value, attrs
            FROM core.observation
            WHERE {where_sql}
            ORDER BY ts ASC, entity_id ASC
            """,
            params,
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


def fetch_daily_weather_features(
    conn: psycopg.Connection[Any],
    day_from: date,
    day_to: date,
) -> dict[date, DailyWeatherFeature]:
    """Aggregate HKT daily weather features in SQL over core.observation without loading 10-min rows."""
    if day_from > day_to:
        return {}
    utc_from = datetime(day_from.year, day_from.month, day_from.day, 0, 0, tzinfo=_HKT).astimezone(
        timezone.utc
    )
    utc_to = (
        datetime(day_to.year, day_to.month, day_to.day, 0, 0, tzinfo=_HKT) + timedelta(days=1)
    ).astimezone(timezone.utc)
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT (ts AT TIME ZONE 'Asia/Hong_Kong')::date AS day_hkt,
                   avg(value) FILTER (WHERE metric_id = 'weather.temperature') AS mean_temp,
                   max(value) FILTER (WHERE metric_id = 'weather.temperature') AS max_temp,
                   max(value) FILTER (WHERE metric_id = 'weather.wind.gust') AS max_gust,
                   min(value) FILTER (WHERE metric_id = 'weather.visibility') AS min_visibility
            FROM core.observation
            WHERE metric_id IN ('weather.temperature', 'weather.wind.gust', 'weather.visibility')
              AND ts >= %s AND ts < %s
            GROUP BY 1
            ORDER BY 1 ASC
            """,
            (utc_from, utc_to),
        )
        rows = cur.fetchall()
    return {
        r[0]: DailyWeatherFeature(
            day_hkt=r[0],
            mean_temp=float(r[1]) if r[1] is not None else None,
            max_temp=float(r[2]) if r[2] is not None else None,
            max_gust=float(r[3]) if r[3] is not None else None,
            min_visibility=float(r[4]) if r[4] is not None else None,
        )
        for r in rows
    }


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


def upsert_border_daily_flow(
    conn: psycopg.Connection[Any],
    rows: list[BorderDailyFlowRow],
    *,
    run_id: UUID,
    algo_version: str,
) -> int:
    if not rows:
        return 0
    ordered = sorted(rows, key=lambda r: r.day_hkt)
    params = [
        (
            r.day_hkt,
            r.day_type,
            r.active_ports,
            r.arrival_total,
            r.departure_total,
            r.net_flow,
            r.total_traffic,
            r.hk_residents_total,
            r.mainland_visitors_total,
            r.other_visitors_total,
            r.rolling_7d_total,
            r.top_port_entity_id,
            r.top_port_total,
            r.weather_mean_temp,
            r.weather_max_temp,
            r.weather_max_gust,
            r.weather_min_visibility,
            r.weather_flag,
            run_id,
            algo_version,
        )
        for r in ordered
    ]
    with conn.cursor() as cur:
        cur.executemany(
            """
            INSERT INTO mart.border_daily_flow (
                day_hkt, day_type, active_ports,
                arrival_total, departure_total, net_flow, total_traffic,
                hk_residents_total, mainland_visitors_total, other_visitors_total,
                rolling_7d_total, top_port_entity_id, top_port_total,
                weather_mean_temp, weather_max_temp, weather_max_gust, weather_min_visibility,
                weather_flag, run_id, algo_version
            ) VALUES (
                %s, %s, %s,
                %s, %s, %s, %s,
                %s, %s, %s,
                %s, %s, %s,
                %s, %s, %s, %s,
                %s, %s, %s
            )
            ON CONFLICT (day_hkt) DO UPDATE SET
                day_type = EXCLUDED.day_type,
                active_ports = EXCLUDED.active_ports,
                arrival_total = EXCLUDED.arrival_total,
                departure_total = EXCLUDED.departure_total,
                net_flow = EXCLUDED.net_flow,
                total_traffic = EXCLUDED.total_traffic,
                hk_residents_total = EXCLUDED.hk_residents_total,
                mainland_visitors_total = EXCLUDED.mainland_visitors_total,
                other_visitors_total = EXCLUDED.other_visitors_total,
                rolling_7d_total = EXCLUDED.rolling_7d_total,
                top_port_entity_id = EXCLUDED.top_port_entity_id,
                top_port_total = EXCLUDED.top_port_total,
                weather_mean_temp = EXCLUDED.weather_mean_temp,
                weather_max_temp = EXCLUDED.weather_max_temp,
                weather_max_gust = EXCLUDED.weather_max_gust,
                weather_min_visibility = EXCLUDED.weather_min_visibility,
                weather_flag = EXCLUDED.weather_flag,
                run_id = EXCLUDED.run_id,
                algo_version = EXCLUDED.algo_version,
                updated_at = now()
            """,
            params,
        )
    return len(ordered)


def upsert_border_summary_metrics(
    conn: psycopg.Connection[Any],
    rows: list[BorderSummaryMetricRow],
    *,
    run_id: UUID,
    algo_version: str,
) -> int:
    if not rows:
        return 0
    ordered = sorted(rows, key=lambda r: r.summary_key)
    params = [
        (
            r.summary_key,
            r.as_of_day_hkt,
            Jsonb(r.payload),
            run_id,
            algo_version,
        )
        for r in ordered
    ]
    with conn.cursor() as cur:
        cur.executemany(
            """
            INSERT INTO mart.border_summary_metric (
                summary_key, as_of_day_hkt, payload, run_id, algo_version
            ) VALUES (
                %s, %s, %s, %s, %s
            )
            ON CONFLICT (summary_key) DO UPDATE SET
                as_of_day_hkt = EXCLUDED.as_of_day_hkt,
                payload = EXCLUDED.payload,
                run_id = EXCLUDED.run_id,
                algo_version = EXCLUDED.algo_version,
                updated_at = now()
            """,
            params,
        )
    return len(ordered)
