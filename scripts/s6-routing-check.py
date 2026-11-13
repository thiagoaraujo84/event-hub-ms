"""Verify Java outbox recovery when confirmed has no route, without deleting the durable queue.

Pauses only Notifications, temporarily unbinds its known routing key and restores it in finally.
All resources and registrations are fictional; user files and volumes are never removed.
"""

import base64
import json
import os
import subprocess
import tempfile
import time
import urllib.parse
import urllib.request
from pathlib import Path
from uuid import UUID

ROOT = Path(__file__).resolve().parents[1]


def main():
    env = os.environ.copy()
    for line in (ROOT / ".env").read_text(encoding="utf-8-sig").splitlines():
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            env[key] = value

    def compose(*args):
        result = subprocess.run(
            ["docker", "compose", *args], cwd=ROOT, env=env, capture_output=True, text=True, timeout=90
        )
        if result.returncode:
            raise RuntimeError("COMPOSE_OPERATION_FAILED")
        return result.stdout.strip()

    def rabbit(path, method="GET", body=None):
        credentials = base64.b64encode(
            (env["RABBITMQ_USER"] + ":" + env["RABBITMQ_PASSWORD"]).encode()
        ).decode()
        request = urllib.request.Request(
            "http://127.0.0.1:15672/api/" + path,
            method=method,
            headers={"Authorization": "Basic " + credentials, "Content-Type": "application/json"},
            data=None if body is None else json.dumps(body).encode(),
        )
        with urllib.request.urlopen(request, timeout=10) as response:
            data = response.read()
            return json.loads(data) if data else None

    binding_path = "bindings/%2F/e/registrations.events/q/notifications.registrations"
    bindings = rabbit("exchanges/%2F/registrations.events/bindings/source")
    confirmed = [
        b
        for b in bindings
        if b["routing_key"] == "registration.confirmed.v1"
        or any(wildcard in b["routing_key"] for wildcard in ("*", "#"))
    ]
    if len(confirmed) != 1 or confirmed[0]["destination"] != "notifications.registrations":
        raise RuntimeError("REFUSE_TO_CHANGE_UNEXPECTED_BINDINGS")
    binding = confirmed[0]
    backup = Path(tempfile.mkdtemp(prefix="eventhub-s6-binding-")) / "binding.json"
    backup.write_text(json.dumps(binding, indent=2), encoding="utf-8")
    if "notifications" not in compose("ps", "--status", "running", "--services").splitlines():
        raise RuntimeError("NOTIFICATIONS_MUST_START_RUNNING")
    restore_needed = False
    try:
        compose("stop", "notifications")
        # Preserve the queue/messages; remove only the binding to exercise a real publisher return.
        restore_needed = True
        rabbit(binding_path + "/" + urllib.parse.quote(binding["properties_key"], safe=""), "DELETE")
        created = compose(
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
        result = json.loads(created.splitlines()[-1])
        assert result["status"] == "CONFIRMED"
        rid = str(UUID(result["registrationId"]))
        pending_sql = f"""SELECT count(*) FROM outbox WHERE type='registration.confirmed.v1'
            AND payload->>'registrationId'='{rid}' AND published_at IS NULL AND next_attempt_at > now()"""
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            # Test diagnostics use each database's own owner; the Python service never reads Registrations DB.
            pending = compose(
                "exec",
                "-T",
                "postgres",
                "psql",
                "-U",
                "registrations",
                "-d",
                "registrations",
                "-Atc",
                pending_sql,
            )
            if pending == "1":
                break
            time.sleep(1)
        else:
            raise RuntimeError("EXPECTED_CONFIRMED_PENDING_IN_JAVA_OUTBOX")
        print(f"T017: inscrição confirmada e outbox pendente sem rota; registrationId={rid}", flush=True)
    finally:
        try:
            if restore_needed:
                rabbit(
                    binding_path,
                    "POST",
                    {"routing_key": binding["routing_key"], "arguments": binding["arguments"]},
                )
        finally:
            compose("start", "notifications")
    delivered_sql = (
        f"SELECT count(*) FROM notification_delivery WHERE registration_id='{rid}' AND state='DELIVERED'"
    )
    deadline = time.monotonic() + 90  # Existing Java unroutable backoff defaults to 60 seconds.
    while time.monotonic() < deadline:
        delivered = compose(
            "exec",
            "-T",
            "postgres",
            "psql",
            "-U",
            "notifications",
            "-d",
            "notifications",
            "-Atc",
            delivered_sql,
        )
        if delivered == "1":
            print("T017: rota restaurada; publicação retomada e entrega concluída", flush=True)
            print(f"Backup da configuração de binding preservado em: {backup}", flush=True)
            return
        time.sleep(1)
    raise RuntimeError("DELIVERY_RECOVERY_TIMEOUT")


if __name__ == "__main__":
    try:
        main()
    except Exception:
        print("FALHA: teste de rota incompleto; conferir binding e logs sanitizados", flush=True)
        raise SystemExit(1) from None
