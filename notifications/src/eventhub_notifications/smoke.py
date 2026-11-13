"""Local Compose acceptance: real Java API -> RabbitMQ -> Python -> own PostgreSQL.

Run only explicitly via scripts/s6-smoke.sh; creates demo resources and a dedicated test OIDC client.
No user files or existing resources are deleted.
"""

import argparse
import asyncio
import json
import os
from datetime import UTC, datetime, timedelta
from uuid import uuid4

import httpx
import sqlalchemy as sa

from .config import Settings
from .db import make_engine
from .models import attempt, delivery, processed


async def wait_for_notice(settings, registration_id, event_type, correlation_id=None):
    from uuid import UUID

    engine = make_engine(settings)
    try:
        for _ in range(30):
            async with engine.connect() as conn:
                rows = (
                    (
                        await conn.execute(
                            sa.select(delivery).where(
                                delivery.c.registration_id == UUID(registration_id),
                                delivery.c.event_type == event_type,
                            )
                        )
                    )
                    .mappings()
                    .all()
                )
                if rows and rows[0]["state"] == "DELIVERED":
                    assert len(rows) == 1
                    row = rows[0]
                    if correlation_id is not None:
                        assert str(row["correlation_id"]) == correlation_id
                    assert await conn.scalar(
                        sa.select(processed.c.message_id).where(processed.c.message_id == row["message_id"])
                    )
                    assert (
                        await conn.scalar(
                            sa.select(sa.func.count())
                            .select_from(attempt)
                            .where(attempt.c.message_id == row["message_id"], attempt.c.result == "SUCCEEDED")
                        )
                        == 1
                    )
                    return
            await asyncio.sleep(1)
        raise AssertionError("notification delivery timeout")
    finally:
        await engine.dispose()


async def run(*, create_only=False, promotion=False, notices=False):
    settings = Settings.from_env()
    kc = settings.keycloak_base_url
    realm = settings.keycloak_realm
    base = "http://gateway:8080/api"
    async with httpx.AsyncClient(timeout=10, follow_redirects=False) as http:
        admin = await http.post(
            f"{kc}/realms/master/protocol/openid-connect/token",
            data={
                "grant_type": "password",
                "client_id": "admin-cli",
                "username": os.environ["KEYCLOAK_ADMIN_USER"],
                "password": os.environ["KEYCLOAK_ADMIN_PASSWORD"],
            },
        )
        admin.raise_for_status()
        headers = {"Authorization": "Bearer " + admin.json()["access_token"]}
        client_id = "s6-smoke-client"
        created = await http.post(
            f"{kc}/admin/realms/{realm}/clients",
            headers=headers,
            json={
                "clientId": client_id,
                "publicClient": True,
                "directAccessGrantsEnabled": True,
                "standardFlowEnabled": False,
            },
        )
        assert created.status_code in (201, 409), "test client creation failed"

        async def token(user):
            response = await http.post(
                f"{kc}/realms/{realm}/protocol/openid-connect/token",
                data={
                    "grant_type": "password",
                    "client_id": client_id,
                    "username": user,
                    "password": os.environ["SEED_USER_PASSWORD"],
                },
            )
            response.raise_for_status()
            return {"Authorization": "Bearer " + response.json()["access_token"]}

        organizer = await token("organizer@eventhub.local")
        participant = await token("participant@eventhub.local")

        async def post(path, auth, body=None, extra=None):
            response = await http.post(base + path, headers={**auth, **(extra or {})}, json=body)
            assert response.status_code in (200, 201), f"API operation failed: {response.status_code}"
            return response.json()

        def iso(seconds):
            return (datetime.now(UTC) + timedelta(seconds=seconds)).isoformat()

        event = await post(
            "/organizations/10000000-0000-4000-8000-000000000001/events",
            organizer,
            {
                "title": "S6 smoke",
                "description": "Confirmação com aviso simulado",
                "startsAt": iso(3600),
                "endsAt": iso(86400),
            },
        )
        await post(f"/events/{event['eventId']}/publish", organizer)
        activity = await post(
            f"/events/{event['eventId']}/activities",
            organizer,
            {
                "title": "S6 smoke",
                "startsAt": iso(7200),
                "endsAt": iso(10800),
                "price": "0.00",
                "capacity": 1 if promotion else 2,
                "registrationOpensAt": iso(-3600),
                "registrationClosesAt": iso(3600),
                "waitlistEnabled": promotion,
            },
        )
        activity_id = activity["activityId"]
        await post(f"/activities/{activity_id}/publish", organizer)
        for _ in range(30):
            available = await http.get(f"{base}/activities/{activity_id}/availability", headers=participant)
            if available.status_code == 200:
                break
            await asyncio.sleep(1)
        else:
            raise AssertionError("activity replica timeout")
        correlation_id = str(uuid4())
        registration = await post(
            "/registrations",
            participant,
            {"activityId": activity_id},
            {"Idempotency-Key": "s6-" + str(uuid4()), "X-Correlation-Id": correlation_id},
        )
        assert registration["status"] == "CONFIRMED"
        original_registration_id = registration["id"]
        if promotion:
            # Create only fictional test data; do not change roles/credentials of existing seed users.
            seed = await http.get(
                f"{kc}/admin/realms/{realm}/users/00000000-0000-4000-8000-000000000001", headers=headers
            )
            seed.raise_for_status()
            username = "s6-promotion-" + uuid4().hex + "@eventhub.local"
            created_user = await http.post(
                f"{kc}/admin/realms/{realm}/users",
                headers=headers,
                json={
                    "username": username,
                    "email": username,
                    "emailVerified": True,
                    "enabled": True,
                    "firstName": "Teste",
                    "lastName": "Promocao",
                    "attributes": seed.json().get("attributes", {}),
                    "credentials": [
                        {"type": "password", "value": os.environ["SEED_USER_PASSWORD"], "temporary": False}
                    ],
                },
            )
            assert created_user.status_code == 201, "fictional participant creation failed"
            user_id = created_user.headers["Location"].rstrip("/").split("/")[-1]
            role = await http.get(f"{kc}/admin/realms/{realm}/roles/PARTICIPANT", headers=headers)
            role.raise_for_status()
            assigned = await http.post(
                f"{kc}/admin/realms/{realm}/users/{user_id}/role-mappings/realm",
                headers=headers,
                json=[role.json()],
            )
            assert assigned.status_code == 204
            promoted_participant = await token(username)
            waiting = await post(
                "/registrations",
                promoted_participant,
                {"activityId": activity_id},
                {"Idempotency-Key": "s6-" + str(uuid4())},
            )
            assert waiting["status"] == "WAITLISTED"
            if notices:
                await wait_for_notice(settings, waiting["id"], "registration.created.v1")
                await wait_for_notice(settings, original_registration_id, "registration.confirmed.v1")
            # Cancelling the first fictional registration produces promoted + confirmed for the waiting one.
            correlation_id = str(uuid4())
            cancelled = await post(
                f"/registrations/{registration['id']}/cancel",
                participant,
                extra={"X-Correlation-Id": correlation_id},
            )
            assert cancelled["status"] == "CANCELLED"
            response = await http.get(base + "/registrations/" + waiting["id"], headers=promoted_participant)
            response.raise_for_status()
            registration = response.json()
            assert registration["status"] == "CONFIRMED"
            if notices:
                await wait_for_notice(
                    settings, original_registration_id, "registration.cancelled.v1", correlation_id
                )
        if create_only:
            print(
                json.dumps(
                    {
                        "registrationId": registration["id"],
                        "correlationId": correlation_id,
                        "status": registration["status"],
                    }
                )
            )
            return
        engine = make_engine(settings)
        try:
            from uuid import UUID

            for _ in range(30):
                async with engine.connect() as conn:
                    row = (
                        await conn.execute(
                            sa.select(delivery.c.message_id, delivery.c.correlation_id).where(
                                delivery.c.registration_id == UUID(registration["id"]),
                                delivery.c.event_type == "registration.confirmed.v1",
                                delivery.c.state == "DELIVERED",
                            )
                        )
                    ).first()
                    if row:
                        assert str(row.correlation_id) == correlation_id
                        assert await conn.scalar(
                            sa.select(processed.c.message_id).where(processed.c.message_id == row.message_id)
                        )
                        assert (
                            await conn.scalar(
                                sa.select(sa.func.count())
                                .select_from(delivery)
                                .where(
                                    delivery.c.registration_id == UUID(registration["id"]),
                                    delivery.c.event_type == "registration.confirmed.v1",
                                )
                            )
                            == 1
                        )
                        assert (
                            await conn.scalar(
                                sa.select(sa.func.count())
                                .select_from(attempt)
                                .where(
                                    attempt.c.message_id == row.message_id, attempt.c.result == "SUCCEEDED"
                                )
                            )
                            == 1
                        )
                        print(
                            f"OK: {'promocao -> confirmacao -> Python' if promotion else 'Java -> Python'}; "
                            f"registrationId={registration['id']} "
                            f"correlationId={correlation_id}"
                        )
                        if notices:
                            types = set(
                                (
                                    await conn.execute(
                                        sa.select(delivery.c.event_type).where(
                                            delivery.c.registration_id == UUID(registration["id"])
                                        )
                                    )
                                ).scalars()
                            )
                            assert types == {"registration.created.v1", "registration.confirmed.v1"}
                            print("OK: espera, cancelamento e confirmação após promoção persistidos")
                        break
                await asyncio.sleep(1)
            else:
                raise AssertionError("notification delivery timeout")
        finally:
            await engine.dispose()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Smoke integrado da confirmação de inscrição")
    parser.add_argument("--create-only", action="store_true", help="Cria inscrição sem esperar o aviso")
    parser.add_argument("--promotion", action="store_true", help="Confirma após promoção da lista de espera")
    parser.add_argument("--notices", action="store_true", help="Valida avisos de espera e cancelamento")
    args = parser.parse_args()
    try:
        asyncio.run(
            run(create_only=args.create_only, promotion=args.promotion or args.notices, notices=args.notices)
        )
    except Exception:
        # Never render HTTP requests, responses, tokens or connection credentials.
        print("FALHA: smoke S6; consulte os estados e logs sanitizados do serviço")
        raise SystemExit(1) from None
