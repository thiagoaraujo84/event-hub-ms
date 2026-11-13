import asyncio
import time
from uuid import uuid4

import httpx
import pytest

from eventhub_notifications.keycloak import KeycloakClient, ResolutionError

pytestmark = pytest.mark.integration


async def test_real_service_account_resolves_email_without_event_personal_data():
    from testcontainers.core.container import DockerContainer

    password = uuid4().hex
    secret = uuid4().hex
    participant_id = str(uuid4())
    missing_email_id = str(uuid4())
    # Dedicated ephemeral Keycloak, with no host files or Compose data mounted.
    container = (
        DockerContainer("quay.io/keycloak/keycloak:26.5.2")
        .with_exposed_ports(8080)
        .with_env("KC_BOOTSTRAP_ADMIN_USERNAME", "test-admin")
        .with_env("KC_BOOTSTRAP_ADMIN_PASSWORD", password)
        .with_command("start-dev")
    )
    with container:
        base = f"http://{container.get_container_host_ip()}:{container.get_exposed_port(8080)}"
        async with httpx.AsyncClient(timeout=5, follow_redirects=False) as http:
            deadline = time.monotonic() + 120
            while True:
                try:
                    token = await http.post(
                        base + "/realms/master/protocol/openid-connect/token",
                        data={
                            "grant_type": "password",
                            "client_id": "admin-cli",
                            "username": "test-admin",
                            "password": password,
                        },
                    )
                    if token.status_code == 200:
                        break
                except httpx.HTTPError:
                    pass
                if time.monotonic() >= deadline:
                    raise AssertionError("Keycloak startup timeout")
                await asyncio.sleep(1)
            response = await http.post(
                base + "/admin/realms",
                headers={"Authorization": "Bearer " + token.json()["access_token"]},
                json={
                    "realm": "notifications-test",
                    "enabled": True,
                    "clients": [
                        {
                            "clientId": "notifications-service",
                            "enabled": True,
                            "publicClient": False,
                            "secret": secret,
                            "serviceAccountsEnabled": True,
                            "standardFlowEnabled": False,
                        }
                    ],
                    "users": [
                        {
                            "id": participant_id,
                            "username": "participant",
                            "enabled": True,
                            "email": "participant@example.invalid",
                        },
                        {"id": missing_email_id, "username": "missing-email", "enabled": True},
                        {
                            "username": "service-account-notifications-service",
                            "enabled": True,
                            "serviceAccountClientId": "notifications-service",
                            "clientRoles": {"realm-management": ["view-users"]},
                        },
                    ],
                },
            )
            assert response.status_code == 201
            client = KeycloakClient(http, base, "notifications-test", "notifications-service", secret)
            assert await client.resolve(participant_id) == "participant@example.invalid"
            with pytest.raises(ResolutionError, match="^RECIPIENT_NOT_FOUND$"):
                await client.resolve(str(uuid4()))
            with pytest.raises(ResolutionError, match="^RECIPIENT_EMAIL_MISSING$"):
                await client.resolve(missing_email_id)
            wrong_secret = KeycloakClient(
                http, base, "notifications-test", "notifications-service", uuid4().hex
            )
            with pytest.raises(ResolutionError, match="^KEYCLOAK_AUTH_FAILED$"):
                await wrong_secret.resolve(participant_id)
            # Exercise a real socket timeout, not MockTransport: the deadline expires before network I/O.
            async with httpx.AsyncClient(timeout=1e-9, follow_redirects=False) as impatient_http:
                impatient = KeycloakClient(
                    impatient_http, base, "notifications-test", "notifications-service", secret
                )
                with pytest.raises(ResolutionError, match="^KEYCLOAK_UNAVAILABLE$"):
                    await impatient.resolve(participant_id)
