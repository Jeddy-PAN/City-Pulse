from __future__ import annotations

from pathlib import Path
from psycopg.conninfo import make_conninfo
from pydantic_settings import BaseSettings, SettingsConfigDict


def _default_env_files() -> tuple[str, ...]:
    repo_env = Path(__file__).resolve().parents[3] / "infra" / ".env"
    return (str(repo_env), "../infra/.env", ".env")


class Settings(BaseSettings):
    """Database connection settings loaded from env vars or infra/.env."""

    model_config = SettingsConfigDict(
        env_file=_default_env_files(),
        env_file_encoding="utf-8",
        extra="ignore",
    )

    database_url: str | None = None
    postgres_host: str = "localhost"
    postgres_port: int = 5432
    postgres_db: str = "citypulse"
    postgres_user: str = "citypulse"
    postgres_password: str | None = None
    citypulse_db_password: str | None = None

    def dsn(self) -> str:
        if self.database_url:
            return self.database_url
        password = self.postgres_password or self.citypulse_db_password
        if not password:
            raise ValueError(
                "Missing database password: set DATABASE_URL, POSTGRES_PASSWORD, "
                "or CITYPULSE_DB_PASSWORD (e.g. in infra/.env)."
            )
        return make_conninfo(
            host=self.postgres_host,
            port=self.postgres_port,
            dbname=self.postgres_db,
            user=self.postgres_user,
            password=password,
        )

    def safe_target(self) -> str:
        if self.database_url:
            return "<DATABASE_URL>"
        return f"{self.postgres_user}@{self.postgres_host}:{self.postgres_port}/{self.postgres_db}"
