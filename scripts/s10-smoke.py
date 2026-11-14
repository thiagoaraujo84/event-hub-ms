"""Aceite HTTP Java–RabbitMQ–Python em stack isolada, sem imprimir credenciais."""

import argparse
import asyncio
import json
import shutil
import subprocess
import sys
import time
from datetime import UTC, datetime, timedelta
from pathlib import Path
from uuid import uuid4

import httpx


def run(env_file: Path, recovery_project=None, reorder=False):
    loop_factory = (
        asyncio.SelectorEventLoop if sys.platform == "win32" else asyncio.new_event_loop
    )
    if reorder and not recovery_project:
        raise ValueError("Reordering requires the isolated recovery project")
    if recovery_project and recovery_project != "eventhub-reports-acceptance":
        raise ValueError("Recovery is restricted to the isolated acceptance project")
    env = dict(
        line.split("=", 1)
        for line in env_file.read_text(encoding="utf-8").splitlines()
        if line and not line.startswith("#") and "=" in line
    )
    base = "http://localhost:" + env["PUBLIC_PORT"]
    auth = base + "/auth"
    with httpx.Client(timeout=15) as http:

        def request(method, path, token=None, expected=200, **kwargs):
            headers = kwargs.pop("headers", {})
            if token:
                headers["Authorization"] = "Bearer " + token
            response = http.request(
                method,
                path if path.startswith("http") else base + path,
                headers=headers,
                **kwargs,
            )
            if response.status_code != expected:
                raise RuntimeError(
                    f"HTTP_{response.status_code}: {method} {path.split('?')[0]}"
                )
            return response.json() if response.content else None

        admin = request(
            "POST",
            auth + "/realms/master/protocol/openid-connect/token",
            data={
                "grant_type": "password",
                "client_id": "admin-cli",
                "username": env["KEYCLOAK_ADMIN_USER"],
                "password": env["KEYCLOAK_ADMIN_PASSWORD"],
            },
        )["access_token"]
        client_id = "reports-acceptance-" + uuid4().hex[:8]
        request(
            "POST",
            auth + "/admin/realms/eventhub/clients",
            admin,
            expected=201,
            json={
                "clientId": client_id,
                "publicClient": True,
                "directAccessGrantsEnabled": True,
                "standardFlowEnabled": False,
            },
        )

        def token(username):
            return request(
                "POST",
                auth + "/realms/eventhub/protocol/openid-connect/token",
                data={
                    "grant_type": "password",
                    "client_id": client_id,
                    "username": username,
                    "password": env["SEED_USER_PASSWORD"],
                },
            )["access_token"]

        second_user = "reports-participant-" + uuid4().hex[:8] + "@example.invalid"
        request(
            "POST",
            auth + "/admin/realms/eventhub/users",
            admin,
            expected=201,
            json={
                "username": second_user,
                "email": second_user,
                "enabled": True,
                "emailVerified": True,
                "firstName": "Reports",
                "lastName": "Test",
                "attributes": {
                    "cpfCnpj": ["52998224725"],
                    "postalCode": ["01310100"],
                    "address": ["Rua de Teste"],
                    "addressNumber": ["1"],
                    "province": ["Centro"],
                    "cityName": ["Sao Paulo"],
                    "state": ["SP"],
                },
                "credentials": [
                    {
                        "type": "password",
                        "value": env["SEED_USER_PASSWORD"],
                        "temporary": False,
                    }
                ],
            },
        )
        users = request(
            "GET",
            auth + "/admin/realms/eventhub/users",
            admin,
            params={"username": second_user, "exact": "true"},
        )
        role = request("GET", auth + "/admin/realms/eventhub/roles/PARTICIPANT", admin)
        request(
            "POST",
            auth + f"/admin/realms/eventhub/users/{users[0]['id']}/role-mappings/realm",
            admin,
            expected=204,
            json=[role],
        )
        organizer = token("organizer@eventhub.local")
        participant = token("participant@eventhub.local")
        second = token(second_user)
        now = datetime.now(UTC)
        instant = lambda seconds: (now + timedelta(seconds=seconds)).isoformat()
        organization = "10000000-0000-4000-8000-000000000001"
        event = request(
            "POST",
            f"/api/organizations/{organization}/events",
            organizer,
            expected=201,
            json={
                "title": "Aceite Relatórios " + uuid4().hex[:8],
                "description": "Dados fictícios do aceite S10",
                "startsAt": instant(43200),
                "endsAt": instant(432000),
            },
        )
        event_id = event["eventId"]
        request("POST", f"/api/events/{event_id}/publish", organizer)

        def poll(description, read, predicate):
            deadline = time.monotonic() + 60
            while time.monotonic() < deadline:
                result = read()
                if predicate(result):
                    print("OK " + description)
                    return result
                time.sleep(0.5)
            raise RuntimeError("TIMEOUT: " + description)

        def activity(title, price):
            result = request(
                "POST",
                f"/api/events/{event_id}/activities",
                organizer,
                expected=201,
                json={
                    "title": title,
                    "price": price,
                    "capacity": 1,
                    "startsAt": instant(172800),
                    "endsAt": instant(180000),
                    "registrationOpensAt": instant(-3600),
                    "registrationClosesAt": instant(86400),
                    "waitlistEnabled": True,
                },
            )
            activity_id = result["activityId"]
            request("POST", f"/api/activities/{activity_id}/publish", organizer)

            def available():
                response = http.get(
                    base + f"/api/activities/{activity_id}/availability",
                    headers={"Authorization": "Bearer " + participant},
                )
                return response.status_code == 200

            poll("atividade replicada", available, bool)
            return activity_id

        free, paid = (
            activity("Oficina gratuita", "0.00"),
            activity("Oficina paga", "10.00"),
        )

        def register(activity_id, bearer):
            return request(
                "POST",
                "/api/registrations",
                bearer,
                expected=201,
                headers={"Idempotency-Key": str(uuid4())},
                json={"activityId": activity_id},
            )

        def report(allow_unavailable=False):
            response = http.get(
                base + f"/api/reports/events/{event_id}",
                headers={"Authorization": "Bearer " + organizer},
            )
            if response.status_code == 404:
                return None
            if allow_unavailable and response.status_code in (500, 502, 503):
                return None
            if response.status_code != 200:
                raise RuntimeError("REPORT_HTTP_" + str(response.status_code))
            return response.json()

        first = register(free, participant)
        waiting = register(free, second)
        assert first["status"] == "CONFIRMED" and waiting["status"] == "WAITLISTED"
        poll(
            "confirmação e fila no relatório",
            report,
            lambda value: (
                value and value["registrations"]["byStatus"]["WAITLISTED"] == 1
            ),
        )
        request("POST", f"/api/registrations/{first['id']}/cancel", participant)
        poll(
            "cancelamento e promoção no relatório",
            report,
            lambda value: (
                value
                and value["registrations"]["byStatus"]["CANCELLED"] == 1
                and value["registrations"]["byStatus"]["WAITLISTED"] == 0
            ),
        )
        pending = register(paid, participant)
        assert pending["status"] == "PENDING_PAYMENT"
        poll(
            "reserva paga no relatório",
            report,
            lambda value: (
                value and value["registrations"]["byStatus"]["PENDING_PAYMENT"] == 1
            ),
        )

        def settle_payment(registration):
            payment_path = f"/api/registrations/{registration['id']}/payment"

            def read_payment():
                response = http.get(
                    base + payment_path,
                    headers={"Authorization": "Bearer " + participant},
                )
                if response.status_code == 404:
                    return {}
                if response.status_code != 200:
                    raise RuntimeError("PAYMENT_HTTP_" + str(response.status_code))
                return response.json()

            poll(
                "cobrança criada no stub",
                read_payment,
                lambda value: value.get("status") == "CHARGE_CREATED",
            )
            stub = "http://localhost:" + env["ASAAS_STUB_PORT"]
            state = request("GET", stub + "/__stub/state")
            charge = next(
                item
                for item in state["payments"]
                if item["externalReference"] == registration["id"]
            )
            payment = request("POST", stub + f"/__stub/payments/{charge['id']}/pay")
            assert payment["webhookStatus"] == 200

        settle_payment(pending)
        final = poll(
            "pagamento aprovado e inscrição confirmada no relatório",
            report,
            lambda value: (
                value
                and value["payments"]["approved"] == 1
                and value["registrations"]["byStatus"]["CONFIRMED"] == 2
            ),
        )
        assert final["registrations"]["totalObserved"] == 3
        assert final["registrations"]["byStatus"]["EXPIRED"] is None
        assert all(item["occupiedSeats"] == 1 for item in final["activities"])
        if recovery_project:
            executable = shutil.which("docker")
            if not executable:
                raise RuntimeError("Docker CLI required for recovery scenario")
            compose = [
                executable,
                "compose",
                "-p",
                recovery_project,
                "--env-file",
                str(env_file.resolve()),
            ]
            subprocess.run(
                [*compose, "stop", "reports"],
                check=True,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
            try:
                extra_activity = activity("Oficina durante indisponibilidade", "0.00")
                extra = register(extra_activity, participant)
                assert extra["status"] == "CONFIRMED"
                print("OK inscrição confirmada com Relatórios parado")
            finally:
                subprocess.run(
                    [*compose, "start", "reports"],
                    check=True,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                )
            final = poll(
                "retomada do backlog sem alterar a aprovação",
                lambda: report(True),
                lambda value: (
                    value
                    and value["registrations"]["totalObserved"] == 4
                    and value["registrations"]["byStatus"]["CONFIRMED"] == 3
                    and value["payments"]["approved"] == 1
                ),
            )
        if reorder:
            from s10_event_replay import replay_duplicates, replay_payment_first

            original = final
            subprocess.run(
                [*compose, "stop", "reports"],
                check=True,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
            try:
                reordered_activity = activity(
                    "Oficina com eventos reordenados", "10.00"
                )
                reordered = register(reordered_activity, participant)
                assert reordered["status"] == "PENDING_PAYMENT"
                settle_payment(reordered)
                poll(
                    "confirmação Java antes do replay",
                    lambda: request(
                        "GET", f"/api/registrations/{reordered['id']}", participant
                    ),
                    lambda value: value["status"] == "CONFIRMED",
                )

                def on_orphan():
                    value = poll(
                        "pagamento sem inscrição permanece fora dos totais",
                        lambda: report(True),
                        bool,
                    )
                    assert value["registrations"] == original["registrations"]
                    assert value["payments"] == original["payments"]

                captured = asyncio.run(
                    replay_payment_first(env, env_file, compose, reordered, on_orphan),
                    loop_factory=loop_factory,
                )
            finally:
                subprocess.run(
                    [*compose, "start", "reports"],
                    check=True,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                )
            final = poll(
                "reordenação converge para cinco inscrições e duas aprovações",
                report,
                lambda value: (
                    value
                    and value["registrations"]["totalObserved"] == 5
                    and value["registrations"]["byStatus"]["CONFIRMED"] == 4
                    and value["payments"]["approved"] == 2
                ),
            )
            asyncio.run(replay_duplicates(env, captured), loop_factory=loop_factory)
            repeated = report()
            assert {
                key: value for key, value in repeated.items() if key != "generatedAt"
            } == {key: value for key, value in final.items() if key != "generatedAt"}
            final = repeated
            print(
                "OK duplicatas Java reconhecidas sem alterar métricas nem lastUpdatedAt"
            )
        assert http.get(base + f"/api/reports/events/{event_id}").status_code == 401
        assert (
            http.get(
                base + f"/api/reports/events/{event_id}",
                headers={"Authorization": "Bearer " + participant},
            ).status_code
            == 403
        )
        result = {
            "eventId": event_id,
            "baseUrl": base,
            "registrationIds": [
                first["id"],
                waiting["id"],
                pending["id"],
            ],
            "report": final,
        }
        output = env_file.parent / (
            "s10-result-" + datetime.now().strftime("%Y%m%d-%H%M%S") + ".json"
        )
        output.write_text(json.dumps(result, indent=2), encoding="utf-8")
        print("OK relatório público, autenticação e totais")
        print("Resultado sanitizado: " + str(output))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--env-file", type=Path, required=True)
    parser.add_argument("--recovery-project", choices=["eventhub-reports-acceptance"])
    parser.add_argument("--reorder", action="store_true")
    args = parser.parse_args()
    run(args.env_file, args.recovery_project, args.reorder)
