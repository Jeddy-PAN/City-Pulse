# syntax=docker/dockerfile:1

FROM python:3.13-slim
WORKDIR /app

COPY --from=ghcr.io/astral-sh/uv:latest /uv /uvx /usr/local/bin/

RUN apt-get update \
    && apt-get install -y --no-install-recommends tzdata \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system citypulse \
    && useradd --system --gid citypulse --create-home citypulse

COPY pyproject.toml uv.lock ./
COPY src/ src/
COPY docker-entrypoint.sh /usr/local/bin/docker-entrypoint.sh

RUN uv sync --frozen --no-dev \
    && chmod +x /usr/local/bin/docker-entrypoint.sh \
    && chown -R citypulse:citypulse /app

USER citypulse

ENV PATH="/app/.venv/bin:${PATH}" \
    TZ=Asia/Hong_Kong \
    ANALYTICS_INTERVAL_SECONDS=1800 \
    ANALYTICS_WINDOW=7d

ENTRYPOINT ["/usr/local/bin/docker-entrypoint.sh"]
