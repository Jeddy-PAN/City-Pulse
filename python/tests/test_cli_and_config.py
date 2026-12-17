from datetime import datetime, timedelta, timezone
import pytest

from citypulse_analytics.cli import parse_iso_utc, parse_jobs, parse_window
from citypulse_analytics.config import Settings


def test_parse_window_and_jobs() -> None:
    assert parse_window("24h") == timedelta(hours=24)
    assert parse_window("7d") == timedelta(days=7)
    with pytest.raises(ValueError):
        parse_window("0d")
    with pytest.raises(ValueError):
        parse_window("2w")

    assert parse_jobs("all") == ("daily_summary", "uhi", "anomaly", "border_flow")
    assert parse_jobs("uhi, anomaly") == ("uhi", "anomaly")
    assert parse_jobs("border_flow") == ("border_flow",)
    with pytest.raises(ValueError):
        parse_jobs("unknown_job")


def test_parse_iso_utc() -> None:
    dt = parse_iso_utc("2026-12-17T08:00:00+08:00")
    assert dt == datetime(2026, 12, 17, 0, 0, tzinfo=timezone.utc)


def test_settings_dsn_uses_citypulse_db_password_fallback(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.delenv("DATABASE_URL", raising=False)
    monkeypatch.delenv("POSTGRES_PASSWORD", raising=False)
    s = Settings(_env_file=None, citypulse_db_password="secret", postgres_host="db.local", postgres_port=5432)
    dsn = s.dsn()
    assert "host=db.local" in dsn
    assert "dbname=citypulse" in dsn
    assert "secret" not in s.safe_target()
