import asyncio
import json
import os
import sys
from datetime import UTC, datetime
from pathlib import Path
from uuid import uuid4

import pytest
from alembic.config import Config
from sqlalchemy import create_engine, select
from sqlalchemy.ext.asyncio import create_async_engine

from alembic import command
from eventhub_reports.events import EventDecoder
from eventhub_reports.models import collection_metadata


def pytest_asyncio_loop_factories():
    if sys.platform == "win32":
        return {"selector": asyncio.SelectorEventLoop}
    return {"default": asyncio.new_event_loop}


def pytest_addoption(parser):
    parser.addoption("--integration", action="store_true", help="Run real-container integration tests")


def pytest_collection_modifyitems(config, items):
    if not config.getoption("--integration"):
        for item in items:
            if "integration" in item.keywords:
                item.add_marker(pytest.mark.skip(reason="requires --integration and Docker"))


@pytest.fixture
def make_event():
    def build(event_type="registration.confirmed.v1", version=2, payload=None):
        payload = payload or {
            "registrationId": str(uuid4()),
            "activityId": str(uuid4()),
            "participantId": str(uuid4()),
        }
        aggregate_keys = {
            "registration": "registrationId",
            "payment": "paymentId",
            "activity": "activityId",
            "event": "eventId",
        }
        if event_type.startswith("organization."):
            aggregate_id = f"{payload['organizationId']}:{payload['userId']}"
        else:
            aggregate_id = payload[aggregate_keys[event_type.split(".")[0]]]
        return {
            "messageId": str(uuid4()),
            "type": event_type,
            "occurredAt": datetime.now(UTC).isoformat(),
            "correlationId": str(uuid4()),
            "aggregateId": aggregate_id,
            "aggregateVersion": version,
            "payload": payload,
        }

    return build


@pytest.fixture(scope="module")
def database_url():
    ROOT = Path(__file__).resolve().parents[1]
    from testcontainers.community.postgres import PostgresContainer

    with PostgresContainer("postgres:17-alpine", driver="psycopg") as postgres:
        url = postgres.get_connection_url()
        config = Config(str(ROOT / "alembic.ini"))
        previous = os.environ.get("REPORTS_DATABASE_URL")
        os.environ["REPORTS_DATABASE_URL"] = url
        try:
            command.upgrade(config, "head")
            # A second startup must keep the migration and collection timestamp intact.
            sync_engine = create_engine(url)
            with sync_engine.connect() as connection:
                started_at = connection.scalar(select(collection_metadata.c.collection_started_at))
            command.upgrade(config, "head")
            with sync_engine.connect() as connection:
                assert connection.scalar(select(collection_metadata.c.collection_started_at)) == started_at
            sync_engine.dispose()
        finally:
            if previous is None:
                os.environ.pop("REPORTS_DATABASE_URL", None)
            else:
                os.environ["REPORTS_DATABASE_URL"] = previous
        yield url


@pytest.fixture
async def engine(database_url):
    engine = create_async_engine(database_url)
    yield engine
    await engine.dispose()


@pytest.fixture
def decode():
    ROOT = Path(__file__).resolve().parents[1]
    decoder = EventDecoder(ROOT.parent / "contracts" / "events")
    return lambda event: decoder.decode(json.dumps(event).encode())
