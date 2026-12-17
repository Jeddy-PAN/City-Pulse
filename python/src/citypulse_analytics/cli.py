from __future__ import annotations

import argparse
from datetime import datetime, timedelta, timezone
import re
import sys
import uuid
from zoneinfo import ZoneInfo
import psycopg

from citypulse_analytics import ALGO_VERSION
from citypulse_analytics.config import Settings
from citypulse_analytics.db import (
    create_run,
    fetch_daily_weather_features,
    fetch_observations,
    finish_run,
    list_runs,
    max_observation_ts,
    upsert_anomalies,
    upsert_border_daily_flow,
    upsert_border_summary_metrics,
    upsert_daily_summaries,
    upsert_uhi,
)
from citypulse_analytics.jobs.anomaly import compute_anomalies
from citypulse_analytics.jobs.border_flow import compute_border_flow
from citypulse_analytics.jobs.daily_summary import compute_daily_summaries
from citypulse_analytics.jobs.uhi import compute_uhi

WEATHER_JOBS = ("daily_summary", "uhi", "anomaly")
ALL_JOBS = ("daily_summary", "uhi", "anomaly", "border_flow")
_WINDOW_RE = re.compile(r"^(\d+)([hd])$")
_HKT = ZoneInfo("Asia/Hong_Kong")


def parse_window(spec: str) -> timedelta:
    match = _WINDOW_RE.match(spec.strip().lower())
    if not match:
        raise ValueError(f"Invalid --window '{spec}': expected e.g. 24h, 3d, 7d, 30d")
    amount = int(match.group(1))
    unit = match.group(2)
    if amount <= 0:
        raise ValueError(f"--window must be positive: {spec}")
    return timedelta(hours=amount) if unit == "h" else timedelta(days=amount)


def parse_iso_utc(raw: str) -> datetime:
    dt = datetime.fromisoformat(raw.replace("Z", "+00:00"))
    if dt.tzinfo is None:
        return dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


def parse_jobs(raw: str) -> tuple[str, ...]:
    if raw.strip().lower() == "all":
        return ALL_JOBS
    selected = tuple(dict.fromkeys(part.strip() for part in raw.split(",") if part.strip()))
    unknown = [j for j in selected if j not in ALL_JOBS]
    if not selected or unknown:
        raise ValueError(f"Unknown job(s): {unknown}. Valid choices: {', '.join(ALL_JOBS)} or all")
    return selected


def _resolve_bounds(
    conn: psycopg.Connection[object],
    *,
    delta: timedelta,
    from_raw: str | None,
    to_raw: str | None,
    metric_prefix: str,
) -> tuple[datetime, datetime]:
    if (from_raw is None) != (to_raw is None):
        raise ValueError("Both --from and --to must be specified together.")
    if from_raw is not None and to_raw is not None:
        w_from = parse_iso_utc(from_raw)
        w_to = parse_iso_utc(to_raw)
        if w_from >= w_to:
            raise ValueError("--from must be strictly earlier than --to.")
        return w_from, w_to

    anchor = max_observation_ts(conn, metric_prefix=metric_prefix)
    if anchor is None:
        now = datetime.now(timezone.utc)
        return now - delta, now
    return anchor - delta, anchor + timedelta(seconds=1)


def _cmd_run(args: argparse.Namespace) -> int:
    jobs = parse_jobs(args.jobs)
    if args.border_days <= 0:
        raise ValueError(f"--border-days must be positive: {args.border_days}")

    weather_delta = parse_window(args.window)
    border_delta = timedelta(days=args.border_days)
    run_weather = any(j in WEATHER_JOBS for j in jobs)
    run_border = "border_flow" in jobs

    settings = Settings()
    dsn = settings.dsn()

    with psycopg.connect(dsn) as conn:
        if run_weather:
            w_from, w_to = _resolve_bounds(
                conn,
                delta=weather_delta,
                from_raw=args.from_ts,
                to_raw=args.to_ts,
                metric_prefix="weather.",
            )
        else:
            w_from, w_to = _resolve_bounds(
                conn,
                delta=border_delta,
                from_raw=args.from_ts,
                to_raw=args.to_ts,
                metric_prefix="border.passengers.",
            )

        run_id = uuid.uuid4()
        job_name = "all" if jobs == ALL_JOBS else ",".join(jobs)
        create_run(
            conn,
            run_id=run_id,
            job_name=job_name,
            algo_version=ALGO_VERSION,
            window_from=w_from,
            window_to=w_to,
            params={
                "window": args.window if args.from_ts is None else "explicit",
                "border_days": args.border_days,
                "jobs": list(jobs),
            },
        )

        try:
            summary: dict[str, int] = {}

            if run_weather:
                # Fetch 60 minutes prior when anomaly job runs so temporal_jump has full lookback at window_from.
                fetch_from = w_from - timedelta(minutes=60) if "anomaly" in jobs else w_from
                all_weather_obs = fetch_observations(
                    conn, fetch_from, w_to, metric_prefix="weather."
                )
                window_weather_obs = [o for o in all_weather_obs if o.ts >= w_from]
                summary["observations_read"] = len(window_weather_obs)

                if "daily_summary" in jobs:
                    daily_rows = compute_daily_summaries(window_weather_obs)
                    summary["daily_summary_written"] = upsert_daily_summaries(
                        conn, daily_rows, run_id=run_id, algo_version=ALGO_VERSION
                    )

                if "uhi" in jobs:
                    uhi_rows = compute_uhi(window_weather_obs)
                    summary["uhi_written"] = upsert_uhi(
                        conn, uhi_rows, run_id=run_id, algo_version=ALGO_VERSION
                    )

                if "anomaly" in jobs:
                    anomaly_rows = compute_anomalies(
                        all_weather_obs, window_from=w_from, window_to=w_to
                    )
                    summary["anomaly_written"] = upsert_anomalies(
                        conn, anomaly_rows, run_id=run_id, algo_version=ALGO_VERSION
                    )

            if run_border:
                b_from, b_to = (
                    (w_from, w_to)
                    if (not run_weather and args.from_ts is not None)
                    else _resolve_bounds(
                        conn,
                        delta=border_delta,
                        from_raw=None,
                        to_raw=None,
                        metric_prefix="border.passengers.",
                    )
                )
                border_obs = fetch_observations(
                    conn,
                    b_from,
                    b_to,
                    metric_prefix="border.passengers.",
                    grain="DAY",
                )
                summary["border_observations_read"] = len(border_obs)
                if border_obs:
                    day_from = border_obs[0].ts.astimezone(_HKT).date()
                    day_to = border_obs[-1].ts.astimezone(_HKT).date()
                    weather_by_day = fetch_daily_weather_features(conn, day_from, day_to)
                else:
                    weather_by_day = {}

                border_daily_rows, border_summary_rows = compute_border_flow(
                    border_obs, weather_by_day
                )
                summary["border_daily_written"] = upsert_border_daily_flow(
                    conn, border_daily_rows, run_id=run_id, algo_version=ALGO_VERSION
                )
                summary["border_summary_written"] = upsert_border_summary_metrics(
                    conn, border_summary_rows, run_id=run_id, algo_version=ALGO_VERSION
                )

            conn.commit()
            finish_run(conn, run_id=run_id, status="succeeded", summary=summary)
        except Exception as exc:
            conn.rollback()
            finish_run(
                conn,
                run_id=run_id,
                status="failed",
                summary={},
                error_message=str(exc)[:1000],
            )
            print(f"[FAILED] run_id={run_id} target={settings.safe_target()} error={exc}", file=sys.stderr)
            return 1

    print(
        f"[OK] run_id={run_id} algo={ALGO_VERSION} window=[{w_from.isoformat()}, {w_to.isoformat()}) "
        f"summary={summary}"
    )
    return 0


def _cmd_list_runs(args: argparse.Namespace) -> int:
    settings = Settings()
    with psycopg.connect(settings.dsn()) as conn:
        runs = list_runs(conn, limit=args.limit)

    if not runs:
        print("No analysis runs recorded yet.")
        return 0

    for r in runs:
        dur = (
            f"{(r.finished_at - r.started_at).total_seconds():.2f}s"
            if r.finished_at
            else "running"
        )
        print(
            f"{r.started_at.isoformat()} | {r.run_id} | {r.status:9s} | {r.job_name:14s} | "
            f"{r.algo_version} | [{r.window_from.isoformat()} .. {r.window_to.isoformat()}) | "
            f"{dur} | {r.summary}"
        )
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="citypulse-analytics",
        description="City Pulse Python derived analytics worker (D07)",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    run_p = sub.add_parser("run", help="Execute analytical jobs over a time window")
    run_p.add_argument("--window", default="7d", help="Relative weather window anchored on max(ts), e.g. 24h, 3d, 7d")
    run_p.add_argument("--border-days", type=int, default=365, help="Lookback days for border_flow (default 365)")
    run_p.add_argument("--from", dest="from_ts", default=None, help="Explicit UTC ISO-8601 start (inclusive)")
    run_p.add_argument("--to", dest="to_ts", default=None, help="Explicit UTC ISO-8601 end (exclusive)")
    run_p.add_argument(
        "--jobs",
        default="all",
        help="Comma-separated jobs (daily_summary,uhi,anomaly,border_flow) or all",
    )
    run_p.set_defaults(func=_cmd_run)

    list_p = sub.add_parser("list-runs", help="List recent mart.analysis_run records")
    list_p.add_argument("--limit", type=int, default=10, help="Maximum rows to display")
    list_p.set_defaults(func=_cmd_list_runs)

    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
