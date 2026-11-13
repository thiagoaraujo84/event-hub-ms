"""Capture the actual Java producer message and validate its shared JSON Schema.

Uses an exclusive, temporary inspection queue; never changes user queues or bindings.
Requires the local stack and the notifications development dependencies.
"""

import asyncio
import json
import os
import re
import subprocess
from pathlib import Path

import aio_pika
from jsonschema import Draft202012Validator, FormatChecker

ROOT = Path(__file__).resolve().parents[1]


async def main():
    env = os.environ.copy()
    for line in (ROOT / ".env").read_text(encoding="utf-8-sig").splitlines():
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            env[key] = value
    connection = await aio_pika.connect(
        host="127.0.0.1", port=5672, login=env["RABBITMQ_USER"], password=env["RABBITMQ_PASSWORD"], timeout=5
    )
    schema = json.loads((ROOT / "contracts/events/registration.confirmed.v1.json").read_text())
    validator = Draft202012Validator(schema, format_checker=FormatChecker())
    async with connection:
        channel = await connection.channel()
        exchange = await channel.get_exchange("registrations.events")
        queue = await channel.declare_queue(exclusive=True, auto_delete=True)
        await queue.bind(exchange, "registration.confirmed.v1")
        command = [
            "docker",
            "compose",
            "exec",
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
            "--promotion",
        ]
        result = await asyncio.to_thread(
            subprocess.run, command, cwd=ROOT, env=env, capture_output=True, text=True, timeout=90
        )
        if result.returncode:
            raise RuntimeError("PROMOTION_SMOKE_FAILED")
        registration_id = re.search(r"registrationId=([0-9a-f-]{36})", result.stdout).group(1)
        found = False
        count = 0
        for _ in range(10):
            message = await queue.get(fail=False, timeout=5)
            if message is None:
                if found:
                    break
                await asyncio.sleep(0.2)
                continue
            event = json.loads(message.body)
            validator.validate(event)
            assert str(event["messageId"]) == message.message_id
            assert not {"email", "cpfCnpj", "address", "firstName", "lastName"}.intersection(event["payload"])
            count += 1
            if event["payload"]["registrationId"] == registration_id:
                found = True
            await message.ack()
        assert found, "actual promoted registration confirmation must validate against the JSON Schema"
        print(
            f"OK: {count} mensagens Java validadas no schema; promoção com entrega única; "
            f"registrationId={registration_id}"
        )


if __name__ == "__main__":
    factory = asyncio.SelectorEventLoop if os.name == "nt" else asyncio.new_event_loop
    try:
        asyncio.run(main(), loop_factory=factory)
    except Exception:
        print("FALHA: contrato real ou promoção não validado; conteúdo sensível omitido")
        raise SystemExit(1) from None
