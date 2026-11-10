import asyncio
import shutil
import sys
from datetime import UTC, datetime
from uuid import uuid4

import pytest


def pytest_asyncio_loop_factories():
    # Psycopg needs Selector on Windows. Explicit factories also work for targeted test runs.
    if sys.platform == "win32":
        return {"selector": asyncio.SelectorEventLoop}
    return {"default": asyncio.new_event_loop}


def pytest_addoption(parser):
    parser.addoption("--integration", action="store_true", help="Run real-container integration tests")


def pytest_collection_modifyitems(config, items):
    if config.getoption("--integration"):
        if shutil.which("docker") is None:
            raise pytest.UsageError(
                "--integration requires Docker; integration acceptance cannot be proven here"
            )
        return
    for item in items:
        if "integration" in item.keywords:
            item.add_marker(pytest.mark.skip(reason="requires --integration and Docker (real dependencies)"))


@pytest.fixture
def event():
    registration_id = str(uuid4())
    return {
        "messageId": str(uuid4()),
        "type": "registration.confirmed.v1",
        "occurredAt": datetime.now(UTC).isoformat(),
        "correlationId": str(uuid4()),
        "aggregateId": registration_id,
        "aggregateVersion": 2,
        "payload": {
            "registrationId": registration_id,
            "activityId": str(uuid4()),
            "participantId": str(uuid4()),
        },
    }
