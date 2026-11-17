import asyncio
import json
import logging
from types import SimpleNamespace
from unittest.mock import AsyncMock

import httpx
import pytest

from eventhub_notifications.app import create_app
from eventhub_notifications.config import Settings
from eventhub_notifications.logging_config import JsonFormatter, configure_logging, context


@pytest.mark.parametrize(
    "db,broker,status,body", [(True, True, 200, "UP"), (False, True, 503, "DOWN"), (True, False, 503, "DOWN")]
)
async def test_health(db, broker, status, body):
    app = create_app()
    app.state.repository = SimpleNamespace(healthy=AsyncMock(return_value=db))
    app.state.worker = SimpleNamespace(healthy=lambda: broker)
    async with httpx.AsyncClient(transport=httpx.ASGITransport(app), base_url="http://test") as client:
        response = await client.get("/health")
        assert response.status_code == status
        assert response.json() == {"status": body}
        assert (await client.get("/docs")).status_code == 404
        assert (await client.get("/openapi.json")).status_code == 404


async def test_json_logging_context_is_task_local():
    formatter = JsonFormatter()

    async def render(identifier):
        token = context.set({"correlationId": identifier})
        try:
            await asyncio.sleep(0)
            record = logging.LogRecord("test", logging.INFO, "", 0, "simulated", (), None)
            return json.loads(formatter.format(record))["correlationId"]
        finally:
            context.reset(token)

    assert await asyncio.gather(render("first"), render("second")) == ["first", "second"]
    assert context.get() is None


def test_settings_hide_secrets_and_escape_database_url():
    settings = Settings(
        db_password="sentinel@/?", rabbitmq_password="sentinel", keycloak_client_secret="sentinel"
    )
    assert "sentinel" not in repr(settings)
    assert settings.database_url().password == "sentinel@/?"


def test_server_startup_records_use_json(capsys, monkeypatch):
    # Restore handlers after capsys closes its stream; do not contaminate later integration tests.
    for name in (
        "eventhub.notifications",
        "uvicorn",
        "uvicorn.error",
        "uvicorn.access",
        "httpx",
        "httpcore",
        "aio_pika",
        "aiormq",
        "sqlalchemy",
    ):
        logger = logging.getLogger(name)
        for attribute in ("handlers", "level", "propagate"):
            monkeypatch.setattr(logger, attribute, getattr(logger, attribute))
    configure_logging()
    logging.getLogger("uvicorn.error").info("Application startup complete.")
    record = json.loads(capsys.readouterr().err)
    assert record["service"] == "notifications"
    assert record["message"] == "Application startup complete."
