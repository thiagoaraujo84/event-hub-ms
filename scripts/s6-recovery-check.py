"""T09/T10/T24 against an explicitly started local Compose stack.

Creates fictional resources, pauses only Notifications, and temporarily runs a consumer
whose Keycloak address refuses connections. Does not delete user files or volumes.
Requires Python 3.13 plus the notifications development environment.
"""

import base64
import json
import os
import subprocess
import time
import urllib.request
from pathlib import Path
from uuid import UUID, uuid4

ROOT = Path(__file__).resolve().parents[1]


def main():
    env = os.environ.copy()
    for line in (ROOT / ".env").read_text(encoding="utf-8-sig").splitlines():
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            env[key] = value

    def compose(*args):
        result = subprocess.run(
            ["docker", "compose", *args],
            cwd=ROOT,
            env=env,
            capture_output=True,
            text=True,
            timeout=90,
        )
        if result.returncode:
            # Do not echo commands, environment, response bodies or raw dependency errors.
            raise RuntimeError("COMPOSE_OPERATION_FAILED")
        return result.stdout.strip()

    def rabbit(path, body=None):
        credentials = base64.b64encode(
            (env["RABBITMQ_USER"] + ":" + env["RABBITMQ_PASSWORD"]).encode()
        ).decode()
        request = urllib.request.Request(
            "http://127.0.0.1:15672/api/" + path,
            headers={
                "Authorization": "Basic " + credentials,
                "Content-Type": "application/json",
            },
            data=None if body is None else json.dumps(body).encode(),
        )
        with urllib.request.urlopen(request, timeout=10) as response:
            return json.load(response)

    def db(registration_id):
        rid = str(UUID(registration_id))
        sql = f"""SELECT json_build_object(
            'state', d.state,
            'attempts', (SELECT count(*) FROM notification_attempt a WHERE a.message_id=d.message_id),
            'successes', (SELECT count(*) FROM notification_attempt a
                            WHERE a.message_id=d.message_id AND a.result='SUCCEEDED'),
            'failures', (SELECT count(*) FROM notification_attempt a
                            WHERE a.message_id=d.message_id AND a.result='FAILED'),
            'processed', (SELECT count(*) FROM processed_events p WHERE p.message_id=d.message_id),
            'event', json_build_object('messageId', d.message_id, 'type', d.event_type,
                'occurredAt', d.occurred_at, 'correlationId', d.correlation_id,
                'aggregateId', d.registration_id, 'aggregateVersion', d.aggregate_version,
                'payload', json_build_object('registrationId', d.registration_id,
                    'activityId', d.activity_id, 'participantId', d.participant_id)))
            FROM notification_delivery d WHERE d.registration_id = '{rid}'::uuid"""
        output = compose(
            "exec",
            "-T",
            "postgres",
            "psql",
            "-U",
            "notifications",
            "-d",
            "notifications",
            "-Atc",
            sql,
        )
        return json.loads(output) if output else None

    def wait_state(registration_id, expected, timeout=45):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            row = db(registration_id)
            if row and row["state"] == expected:
                return row
            time.sleep(1)
        raise RuntimeError("DELIVERY_STATE_TIMEOUT")

    def create():
        output = compose(
            "run",
            "--rm",
            "--no-deps",
            "-T",
            "-e",
            "KEYCLOAK_ADMIN_USER",
            "-e",
            "KEYCLOAK_ADMIN_PASSWORD",
            "-e",
            "SEED_USER_PASSWORD",
            "notifications",
            "python",
            "-m",
            "eventhub_notifications.smoke",
            "--create-only",
        )
        result = json.loads(output.splitlines()[-1])
        assert result["status"] == "CONFIRMED"
        return result["registrationId"]

    initial = compose("ps", "--status", "running", "--services").splitlines()
    if "notifications" not in initial:
        raise RuntimeError("START_HEALTHY_STACK_FIRST")
    dlq_path = "queues/%2F/notifications.registrations.dlq"
    if rabbit(dlq_path)["messages"] != 0:
        raise RuntimeError("DLQ_NOT_EMPTY_PRESERVE_EXISTING_MESSAGES")
    fault_name = "eventhub-s6-fault-" + uuid4().hex[:10]
    fault_started = False
    try:
        compose("stop", "notifications")
        outage_id = create()
        assert db(outage_id) is None, "stopped consumer must not complete the delivery"
        print(
            f"T09: inscrição confirmada com consumidor parado; registrationId={outage_id}",
            flush=True,
        )
        compose("start", "notifications")
        row = wait_state(outage_id, "DELIVERED")
        assert row["processed"] == row["successes"] == 1
        print("T09: entrega pendente recuperada", flush=True)

        # Republish the original envelope from our own store, retaining its messageId.
        event = row["event"]
        published = rabbit(
            "exchanges/%2F/registrations.events/publish",
            {
                "properties": {
                    "message_id": event["messageId"],
                    "delivery_mode": 2,
                    "content_type": "application/json",
                },
                "routing_key": "registration.confirmed.v1",
                "payload": json.dumps(event),
                "payload_encoding": "string",
            },
        )
        assert published["routed"]
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            if rabbit("queues/%2F/notifications.registrations")["messages"] == 0:
                break
            time.sleep(1)
        row = db(outage_id)
        assert row["successes"] == row["processed"] == row["attempts"] == 1
        print("T10: mensagem repetida sem segunda entrega", flush=True)

        compose("stop", "notifications")
        compose(
            "run",
            "-d",
            "--no-deps",
            "--name",
            fault_name,
            "-e",
            "KEYCLOAK_BASE_URL=http://keycloak:1/auth",
            "notifications",
        )
        fault_started = True
        failure_id = create()
        print(
            f"T24: consulta ao Keycloak indisponível; aguardando retries 5s/30s/120s; "
            f"registrationId={failure_id}",
            flush=True,
        )
        row = wait_state(failure_id, "DEAD_LETTERED", timeout=210)
        assert row["failures"] == row["attempts"] == 4
        assert row["successes"] == row["processed"] == 0
        # Management API queue counters may lag the broker by a few seconds.
        for _ in range(15):
            if rabbit(dlq_path)["messages"] == 1:
                break
            time.sleep(1)
        else:
            raise RuntimeError("EXPECTED_ONE_TEST_MESSAGE_IN_DLQ")
        print("T24: quatro falhas persistidas e mensagem na DLQ", flush=True)
        subprocess.run(
            ["docker", "stop", fault_name],
            env=env,
            capture_output=True,
            check=True,
            timeout=30,
        )
        fault_started = False
        compose("start", "notifications")
        # DLQ was empty before the test; only the test message may be replayed.
        compose(
            "exec",
            "-T",
            "notifications",
            "python",
            "-m",
            "eventhub_notifications.replay",
            "--count",
            "1",
        )
        row = wait_state(failure_id, "DELIVERED")
        assert row["successes"] == row["processed"] == 1
        assert row["failures"] == 4 and row["attempts"] == 5
        print("T24: recuperação após corrigir dependência e reprocessar DLQ", flush=True)
    finally:
        try:
            if fault_started:
                subprocess.run(["docker", "stop", fault_name], env=env, capture_output=True, timeout=30)
        finally:
            compose("start", "notifications")


if __name__ == "__main__":
    try:
        main()
    except Exception:
        print(
            "FALHA: aceite de recuperação incompleto; consultar estados e logs sanitizados",
            flush=True,
        )
        raise SystemExit(1) from None
