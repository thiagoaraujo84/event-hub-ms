import asyncio
import os
import subprocess
import sys
from pathlib import Path

import pytest
import sqlalchemy as sa

from eventhub_notifications.config import Settings
from eventhub_notifications.db import Repository, make_engine
from eventhub_notifications.models import attempt, delivery, processed
from eventhub_notifications.schemas import Confirmation

pytestmark = pytest.mark.integration


@pytest.fixture
def database():
    from testcontainers.community.postgres import PostgresContainer

    # Dedicated disposable test container, never the user's Compose database or volumes.
    with PostgresContainer("postgres:17-alpine") as pg:
        env = {
            **os.environ,
            "DB_HOST": pg.get_container_host_ip(),
            "DB_PORT": str(pg.get_exposed_port(5432)),
            "DB_NAME": pg.dbname,
            "DB_USER": pg.username,
            "DB_PASSWORD": pg.password,
            "RABBITMQ_PASSWORD": pg.password,
            "KEYCLOAK_CLIENT_SECRET": pg.password,
        }
        subprocess.run(
            [sys.executable, "-m", "alembic", "upgrade", "head"],
            cwd=Path(__file__).parents[1],
            env=env,
            check=True,
            capture_output=True,
        )
        yield env


def settings(env):
    return Settings(**{name: env[name.upper()] for name in Settings.model_fields if name.upper() in env})


async def test_atomic_completion_duplicates_and_concurrent_failure(database, event):
    engine = make_engine(settings(database))
    repo = Repository(engine)
    parsed = Confirmation.model_validate(event)
    try:
        assert await repo.healthy()
        first, second = await asyncio.gather(repo.begin(parsed, 0), repo.begin(parsed, 0))
        await repo.complete(parsed.messageId, first)
        assert await repo.fail(parsed.messageId, second, "KEYCLOAK_UNAVAILABLE", True)
        assert await repo.begin(parsed, 3) is None
        async with engine.connect() as conn:
            assert await conn.scalar(sa.select(sa.func.count()).select_from(processed)) == 1
            assert await conn.scalar(sa.select(delivery.c.state)) == "DELIVERED"
            results = (await conn.execute(sa.select(attempt.c.result))).scalars().all()
            assert sorted(results) == ["DUPLICATE", "SUCCEEDED"]
    finally:
        await engine.dispose()


async def test_interrupted_attempt_and_dlq_recovery(database, event):
    engine = make_engine(settings(database))
    repo = Repository(engine)
    parsed = Confirmation.model_validate(event)
    try:
        await repo.begin(parsed, 0)  # Simulated crash after the durable STARTED record.
        attempt_id = await repo.begin(parsed, 3)
        assert not await repo.fail(parsed.messageId, attempt_id, "RECIPIENT_NOT_FOUND", True)
        await repo.mark_dead(parsed.messageId)
        async with engine.connect() as conn:
            assert await conn.scalar(sa.select(delivery.c.state)) == "DEAD_LETTERED"
            assert await conn.scalar(sa.select(sa.func.count()).select_from(processed)) == 0
        recovery = await repo.begin(parsed, 0)
        await repo.complete(parsed.messageId, recovery)
        async with engine.connect() as conn:
            assert await conn.scalar(sa.select(delivery.c.state)) == "DELIVERED"
    finally:
        await engine.dispose()
