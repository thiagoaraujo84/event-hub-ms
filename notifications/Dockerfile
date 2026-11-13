FROM python:3.13-slim AS build
RUN pip install --no-cache-dir uv==0.13.6
WORKDIR /app
COPY notifications/pyproject.toml notifications/uv.lock ./
RUN uv sync --frozen --no-dev --no-install-project
COPY notifications/src ./src
RUN uv sync --frozen --no-dev

FROM python:3.13-slim
WORKDIR /app
COPY --from=build /app/.venv /app/.venv
COPY notifications/src ./src
COPY notifications/alembic ./alembic
COPY notifications/alembic.ini ./
ENV PATH="/app/.venv/bin:$PATH" PYTHONUNBUFFERED=1
RUN useradd --system --uid 10001 notifications
USER notifications
EXPOSE 8080
CMD ["sh", "-c", "alembic upgrade head && exec python -m eventhub_notifications.server"]
