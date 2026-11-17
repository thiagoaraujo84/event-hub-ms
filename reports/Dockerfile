FROM python:3.13-slim AS build
RUN pip install --no-cache-dir uv==0.13.6
WORKDIR /app
COPY reports/pyproject.toml reports/uv.lock ./
RUN uv sync --frozen --no-dev --no-install-project
COPY reports/src ./src
RUN uv sync --frozen --no-dev

FROM python:3.13-slim
WORKDIR /app
COPY --from=build /app/.venv /app/.venv
COPY reports/src ./src
COPY reports/alembic ./alembic
COPY reports/alembic.ini ./
COPY contracts/events ./contracts/events
ENV PATH="/app/.venv/bin:$PATH" PYTHONUNBUFFERED=1 CONTRACTS_DIR=/app/contracts/events
RUN useradd --system --uid 10002 reports
USER reports
EXPOSE 8080
CMD ["python", "-m", "eventhub_reports.server"]
