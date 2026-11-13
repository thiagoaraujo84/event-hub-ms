from unittest.mock import AsyncMock
from uuid import uuid4

import pytest

from eventhub_notifications.delivery import DeliveryService
from eventhub_notifications.keycloak import ResolutionError
from eventhub_notifications.schemas import Confirmation


def setup(event):
    repo = AsyncMock()
    repo.begin.return_value = uuid4()
    repo.fail.return_value = False
    kc = AsyncMock()
    kc.resolve.return_value = "private@example.invalid"
    return repo, kc, DeliveryService(repo, kc), Confirmation.model_validate(event)


async def test_already_processed_does_not_depend_on_keycloak(event):
    repo, kc, service, parsed = setup(event)
    repo.begin.return_value = None
    await service.process(parsed, 0)
    kc.resolve.assert_not_awaited()
    repo.complete.assert_not_awaited()


async def test_simulation_persists_no_email(event):
    repo, kc, service, parsed = setup(event)
    await service.process(parsed, 0)
    repo.complete.assert_awaited_once_with(parsed.messageId, repo.begin.return_value)
    assert "private@example.invalid" not in str(repo.mock_calls)


async def test_failure_commits_history_before_retry(event):
    repo, kc, service, parsed = setup(event)
    kc.resolve.side_effect = ResolutionError("RECIPIENT_NOT_FOUND")
    with pytest.raises(ResolutionError):
        await service.process(parsed, 1)
    repo.fail.assert_awaited_once_with(
        parsed.messageId, repo.begin.return_value, "RECIPIENT_NOT_FOUND", False
    )
    repo.complete.assert_not_awaited()


async def test_concurrent_success_is_not_downgraded(event):
    repo, kc, service, parsed = setup(event)
    kc.resolve.side_effect = ResolutionError("KEYCLOAK_UNAVAILABLE")
    repo.fail.return_value = True
    await service.process(parsed, 3)


async def test_database_failure_is_not_a_keycloak_failure(event):
    repo, kc, service, parsed = setup(event)
    repo.complete.side_effect = RuntimeError("database")
    with pytest.raises(RuntimeError):
        await service.process(parsed, 0)
    repo.fail.assert_not_awaited()
