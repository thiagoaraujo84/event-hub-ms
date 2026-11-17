import time
from pathlib import Path
from uuid import uuid4

import httpx
import jwt
import pytest
import yaml
from jsonschema import Draft202012Validator, FormatChecker

from eventhub_reports.app import create_app
from eventhub_reports.auth import TokenVerifier
from eventhub_reports.db import Repository
from eventhub_reports.projections import apply_event

pytestmark = pytest.mark.integration
CONTRACT = yaml.safe_load(
    (Path(__file__).resolve().parents[2] / "contracts/http/reports.openapi.yaml").read_text(encoding="utf-8")
)


@pytest.fixture(scope="module")
def keycloak():
    from testcontainers.core.container import DockerContainer

    admin_password = uuid4().hex
    secret = uuid4().hex
    container = (
        DockerContainer("quay.io/keycloak/keycloak:26.5.2")
        .with_exposed_ports(8080)
        .with_env("KC_BOOTSTRAP_ADMIN_USERNAME", "reports-test-admin")
        .with_env("KC_BOOTSTRAP_ADMIN_PASSWORD", admin_password)
        .with_command("start-dev")
    )
    with container:
        base = f"http://{container.get_container_host_ip()}:{container.get_exposed_port(8080)}"
        with httpx.Client(timeout=10) as http:
            deadline = time.monotonic() + 150
            while True:
                try:
                    response = http.post(
                        base + "/realms/master/protocol/openid-connect/token",
                        data={
                            "grant_type": "password",
                            "client_id": "admin-cli",
                            "username": "reports-test-admin",
                            "password": admin_password,
                        },
                    )
                    if response.status_code == 200:
                        break
                except httpx.HTTPError:
                    pass
                if time.monotonic() > deadline:
                    pytest.fail("Keycloak startup timeout")
                time.sleep(1)
            roles = ("ORGANIZER", "PARTICIPANT", "ADMIN")
            response = http.post(
                base + "/admin/realms",
                headers={
                    "Authorization": "Bearer " + response.json()["access_token"],
                },
                json={
                    "realm": "reports-test",
                    "enabled": True,
                    "roles": {"realm": [{"name": role} for role in roles]},
                    "clients": [
                        {
                            "clientId": role.lower(),
                            "enabled": True,
                            "publicClient": False,
                            "secret": secret,
                            "serviceAccountsEnabled": True,
                            "standardFlowEnabled": False,
                        }
                        for role in roles
                    ],
                    "users": [
                        {
                            "username": "service-account-" + role.lower(),
                            "enabled": True,
                            "serviceAccountClientId": role.lower(),
                            "realmRoles": [role],
                        }
                        for role in roles
                    ],
                },
            )
            assert response.status_code == 201
            issuer = base + "/realms/reports-test"
            tokens = {}
            for role in roles:
                response = http.post(
                    issuer + "/protocol/openid-connect/token",
                    data={
                        "grant_type": "client_credentials",
                        "client_id": role.lower(),
                        "client_secret": secret,
                    },
                )
                assert response.status_code == 200
                tokens[role] = response.json()["access_token"]
            yield issuer, tokens


@pytest.fixture
async def client(engine, keycloak):
    issuer, _ = keycloak
    app = create_app()
    app.state.repository = Repository(engine)
    app.state.verifier = TokenVerifier(issuer, issuer + "/protocol/openid-connect/certs")
    async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://reports") as http:
        yield http


@pytest.fixture
async def report_data(engine, keycloak, make_event, decode):
    _, tokens = keycloak
    user_id = jwt.decode(tokens["ORGANIZER"], options={"verify_signature": False})["sub"]
    event_id, organization_id = str(uuid4()), str(uuid4())
    await apply_event(
        engine,
        decode(
            make_event(
                "organization.member-added.v1",
                1,
                {
                    "organizationId": organization_id,
                    "userId": user_id,
                },
            )
        ),
    )
    activity_ids = sorted([str(uuid4()), str(uuid4())])
    for activity_id in activity_ids:
        await apply_event(
            engine,
            decode(
                make_event(
                    "activity.published.v1",
                    1,
                    {
                        "activityId": activity_id,
                        "eventId": event_id,
                        "organizationId": organization_id,
                        "capacity": 1,
                        "price": "0.00",
                        "startsAt": "2027-01-01T12:00:00Z",
                        "endsAt": "2027-01-01T13:00:00Z",
                        "registrationOpensAt": "2026-12-01T12:00:00Z",
                        "registrationClosesAt": "2026-12-31T12:00:00Z",
                        "waitlistEnabled": True,
                    },
                )
            ),
        )
    for status in ("WAITLISTED", "CONFIRMED", "PENDING_PAYMENT"):
        await apply_event(
            engine,
            decode(
                make_event(
                    "registration.created.v1",
                    1,
                    {
                        "registrationId": str(uuid4()),
                        "activityId": activity_ids[1],
                        "participantId": str(uuid4()),
                        "status": status,
                    },
                )
            ),
        )
    return event_id, organization_id, user_id, activity_ids


def headers(keycloak, role="ORGANIZER"):
    return {"Authorization": "Bearer " + keycloak[1][role]}


async def test_real_jwt_and_local_projection_match_contract(client, keycloak, report_data):
    event_id, organization_id, _, activity_ids = report_data
    response = await client.get(f"/api/reports/events/{event_id}?limit=1&offset=1", headers=headers(keycloak))
    assert response.status_code == 200
    body = response.json()
    assert body["organizationId"] == organization_id
    assert body["registrations"]["totalObserved"] == 3
    assert body["registrations"]["byStatus"]["EXPIRED"] == 0
    assert body["registrations"]["byStatus"]["PAYMENT_REJECTED"] == 0
    assert body["coverage"]["registrationFailures"] is True
    assert body["coverage"]["paymentFailures"] is False
    assert body["payments"]["approved"] == 0
    assert body["activities"] == [
        {
            "activityId": activity_ids[1],
            "declaredCapacity": 1,
            "occupiedSeats": 2,
            "waitlisted": 1,
            "exceedsDeclaredCapacity": True,
        }
    ]
    assert body["page"] == {"limit": 1, "offset": 1, "totalActivities": 2}
    schema = {"$ref": "#/components/schemas/EventReport", "components": CONTRACT["components"]}
    Draft202012Validator(schema, format_checker=FormatChecker()).validate(body)
    assert response.headers["X-Correlation-Id"]
    empty = await client.get(f"/api/reports/events/{event_id}?offset=99", headers=headers(keycloak))
    assert empty.json()["activities"] == []
    assert empty.json()["registrations"] == body["registrations"]
    huge_offset = 10**30
    beyond_bigint = await client.get(
        f"/api/reports/events/{event_id}?offset={huge_offset}", headers=headers(keycloak)
    )
    assert beyond_bigint.status_code == 200
    assert beyond_bigint.json()["activities"] == []
    assert beyond_bigint.json()["page"]["offset"] == huge_offset


@pytest.mark.parametrize("role,expected", [(None, 401), ("PARTICIPANT", 403), ("ADMIN", 403)])
async def test_missing_token_and_insufficient_roles(client, keycloak, role, expected):
    response = await client.get(
        f"/api/reports/events/{uuid4()}", headers=headers(keycloak, role) if role else {}
    )
    assert response.status_code == expected
    assert response.headers["content-type"].startswith("application/problem+json")


async def test_invalid_token_and_forged_identity_are_rejected(client, keycloak, report_data):
    event_id, _, _, _ = report_data
    invalid = await client.get(f"/api/reports/events/{event_id}", headers={"Authorization": "Bearer broken"})
    assert invalid.status_code == 401
    forged = await client.get(
        f"/api/reports/events/{uuid4()}",
        headers={
            **headers(keycloak),
            "X-User-Id": report_data[2],
            "X-Organization-Id": report_data[1],
        },
    )
    assert forged.status_code == 404


async def test_revocation_survives_old_added_event(client, engine, keycloak, report_data, make_event, decode):
    event_id, organization_id, user_id, _ = report_data
    payload = {"organizationId": organization_id, "userId": user_id}
    await apply_event(engine, decode(make_event("organization.member-removed.v1", 3, payload)))
    await apply_event(engine, decode(make_event("organization.member-added.v1", 2, payload)))
    response = await client.get(f"/api/reports/events/{event_id}", headers=headers(keycloak))
    assert response.status_code == 404


@pytest.mark.parametrize("suffix", ["?limit=0", "?limit=101", "?offset=-1", "?limit=abc"])
async def test_invalid_pagination_is_400(client, keycloak, suffix):
    response = await client.get(f"/api/reports/events/{uuid4()}{suffix}", headers=headers(keycloak))
    assert response.status_code == 400
    assert response.json()["errors"][0] == {"field": suffix.split("=")[0][1:], "message": "Valor inválido"}


async def test_health_is_down_until_consumer_is_connected(client):
    response = await client.get("/health")
    assert response.status_code == 503
    assert response.json() == {"status": "DOWN"}


async def test_authentication_precedes_identifier_validation(client):
    response = await client.get("/api/reports/events/invalid-identifier")
    assert response.status_code == 401


async def test_valid_organizer_cannot_access_another_organization(
    client,
    engine,
    keycloak,
    report_data,
    make_event,
    decode,
):
    other_event = make_event(
        "event.published.v1",
        1,
        {
            "eventId": str(uuid4()),
            "organizationId": str(uuid4()),
        },
    )
    await apply_event(engine, decode(other_event))
    response = await client.get(
        f"/api/reports/events/{other_event['aggregateId']}",
        headers={
            **headers(keycloak),
            "X-Organization-Id": other_event["payload"]["organizationId"],
            "X-User-Id": report_data[2],
        },
    )
    assert response.status_code == 404


async def test_payment_is_joined_later_and_survives_registration_cancellation(
    client,
    engine,
    keycloak,
    report_data,
    make_event,
    decode,
):
    event_id, _, _, activity_ids = report_data
    registration = make_event(
        "registration.created.v1",
        1,
        {
            "registrationId": str(uuid4()),
            "activityId": activity_ids[0],
            "participantId": str(uuid4()),
            "status": "PENDING_PAYMENT",
        },
    )
    payment = make_event(
        "payment.approved.v1",
        9,
        {
            "paymentId": str(uuid4()),
            "registrationId": registration["aggregateId"],
            "amount": "20.00",
        },
    )
    await apply_event(engine, decode(payment))
    response = await client.get(f"/api/reports/events/{event_id}", headers=headers(keycloak))
    assert response.json()["payments"]["approved"] == 0
    await apply_event(engine, decode(registration))
    response = await client.get(f"/api/reports/events/{event_id}", headers=headers(keycloak))
    assert response.json()["payments"]["approved"] == 1
    assert response.json()["registrations"]["byStatus"]["PENDING_PAYMENT"] == 2
    cancelled = make_event(
        "registration.cancelled.v1",
        2,
        {
            **registration["payload"],
            "reason": "PARTICIPANT_REQUEST",
        },
    )
    await apply_event(engine, decode(cancelled))
    response = await client.get(f"/api/reports/events/{event_id}", headers=headers(keycloak))
    assert response.json()["payments"]["approved"] == 1
    assert response.json()["registrations"]["byStatus"]["CANCELLED"] == 1


async def test_authorization_and_counts_remain_in_the_same_snapshot(
    engine,
    report_data,
    make_event,
    decode,
):
    from sqlalchemy import text

    from eventhub_reports.db import EventNotFound

    event_id, organization_id, user_id, activity_ids = report_data

    class ConcurrentChangeRepository(Repository):
        async def read_snapshot(self, connection, event_id, user_id, limit, offset):
            assert await connection.get_isolation_level() == "REPEATABLE READ"
            assert await connection.scalar(text("SHOW transaction_read_only")) == "on"
            before = await super().read_snapshot(connection, event_id, user_id, limit, offset)
            await apply_event(
                engine,
                decode(
                    make_event(
                        "registration.confirmed.v1",
                        2,
                        {
                            "registrationId": str(uuid4()),
                            "activityId": activity_ids[0],
                            "participantId": str(uuid4()),
                        },
                    )
                ),
            )
            await apply_event(
                engine,
                decode(
                    make_event(
                        "organization.member-removed.v1",
                        3,
                        {
                            "organizationId": organization_id,
                            "userId": user_id,
                        },
                    )
                ),
            )
            after = await super().read_snapshot(connection, event_id, user_id, limit, offset)
            assert after == before
            return after

    report = await ConcurrentChangeRepository(engine).report(event_id, user_id)
    assert report["registrations"]["totalObserved"] == 3
    with pytest.raises(EventNotFound):
        await Repository(engine).report(event_id, user_id)


async def test_s5_outcomes_are_counted_and_release_the_seat(client, keycloak, engine, make_event, decode):
    _, tokens = keycloak
    user_id = jwt.decode(tokens["ORGANIZER"], options={"verify_signature": False})["sub"]
    event_id, organization_id, activity_id = str(uuid4()), str(uuid4()), str(uuid4())
    for event in (
        make_event("organization.member-added.v1", 1, {"organizationId": organization_id, "userId": user_id}),
        make_event(
            "activity.published.v1",
            1,
            {
                "activityId": activity_id,
                "eventId": event_id,
                "organizationId": organization_id,
                "capacity": 5,
                "price": "10.00",
                "startsAt": "2027-01-01T12:00:00Z",
                "endsAt": "2027-01-01T13:00:00Z",
                "registrationOpensAt": "2026-12-01T12:00:00Z",
                "registrationClosesAt": "2026-12-31T12:00:00Z",
                "waitlistEnabled": True,
            },
        ),
    ):
        await apply_event(engine, decode(event))

    def registration(status):
        return {
            "registrationId": str(uuid4()),
            "activityId": activity_id,
            "participantId": str(uuid4()),
            "status": status,
        }

    pending, expired, rejected, rejected_late_created = (registration("PENDING_PAYMENT") for _ in range(4))
    for payload in (pending, expired, rejected):
        await apply_event(engine, decode(make_event("registration.created.v1", 1, payload)))
    await apply_event(
        engine,
        decode(make_event("registration.expired.v1", 2, {k: v for k, v in expired.items() if k != "status"})),
    )
    for payload in (rejected, rejected_late_created):
        await apply_event(
            engine,
            decode(
                make_event(
                    "payment.rejected.v1",
                    2,
                    {
                        "paymentId": str(uuid4()),
                        "registrationId": payload["registrationId"],
                        "reason": "REFUSED",
                    },
                )
            ),
        )
    # a rejeição pode chegar antes da inscrição: o resultado não depende da ordem
    await apply_event(engine, decode(make_event("registration.created.v1", 1, rejected_late_created)))
    # aprovação tardia não desfaz a rejeição nem confirma a inscrição
    await apply_event(
        engine,
        decode(
            make_event(
                "payment.approved.v1",
                3,
                {"paymentId": str(uuid4()), "registrationId": rejected["registrationId"], "amount": "10.00"},
            )
        ),
    )

    response = await client.get(f"/api/reports/events/{event_id}", headers=headers(keycloak))
    assert response.status_code == 200
    body = response.json()
    assert body["registrations"]["byStatus"] == {
        "WAITLISTED": 0,
        "PENDING_PAYMENT": 1,
        "CONFIRMED": 0,
        "CANCELLED": 0,
        "EXPIRED": 1,
        "PAYMENT_REJECTED": 2,
    }
    assert body["registrations"]["totalObserved"] == 4
    assert body["activities"][0]["occupiedSeats"] == 1
    assert body["coverage"]["registrationFailures"] is True
    assert body["payments"]["refused"] is None
    schema = {"$ref": "#/components/schemas/EventReport", "components": CONTRACT["components"]}
    Draft202012Validator(schema, format_checker=FormatChecker()).validate(body)
