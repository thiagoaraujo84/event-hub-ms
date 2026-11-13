"""Capture the actual Java producer message and validate its shared JSON Schema.

Uses an exclusive, temporary inspection queue; never changes user queues or bindings.
Requires the local stack and the notifications development dependencies.
"""

import argparse
import asyncio
import json
import os
import re
import subprocess
from pathlib import Path

import aio_pika
from jsonschema import Draft202012Validator, FormatChecker

ROOT = Path(__file__).resolve().parents[1]


async def main(notices=False):
    env = os.environ.copy()
    for line in (ROOT / ".env").read_text(encoding="utf-8-sig").splitlines():
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            env[key] = value
    connection = await aio_pika.connect(
        host="127.0.0.1", port=5672, login=env["RABBITMQ_USER"], password=env["RABBITMQ_PASSWORD"], timeout=5
    )
    event_types = ["registration.confirmed.v1"]
    if notices:
        event_types += ["registration.created.v1", "registration.cancelled.v1"]
    validators = {
        event_type: Draft202012Validator(
            json.loads((ROOT / f"contracts/events/{event_type}.json").read_text()),
            format_checker=FormatChecker(),
        )
        for event_type in event_types
    }
    async with connection:
        channel = await connection.channel()
        exchange = await channel.get_exchange("registrations.events")
        queue = await channel.declare_queue(exclusive=True, auto_delete=True)
        for event_type in event_types:
            await queue.bind(exchange, event_type)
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
            "--notices" if notices else "--promotion",
        ]
        result = await asyncio.to_thread(
            subprocess.run, command, cwd=ROOT, env=env, capture_output=True, text=True, timeout=90
        )
        if result.returncode:
            raise RuntimeError("PROMOTION_SMOKE_FAILED")
        registration_id = re.search(r"registrationId=([0-9a-f-]{36})", result.stdout).group(1)
        found = False
        count = 0
        observed = set()
        for _ in range(30):
            message = await queue.get(fail=False, timeout=5)
            if message is None:
                if found:
                    break
                await asyncio.sleep(0.2)
                continue
            event = json.loads(message.body)
            validators[event["type"]].validate(event)
            observed.add(event["type"])
            assert str(event["messageId"]) == message.message_id
            assert not {"email", "cpfCnpj", "address", "firstName", "lastName"}.intersection(event["payload"])
            count += 1
            if event["payload"]["registrationId"] == registration_id:
                found = True
            await message.ack()
        assert found, "actual promoted registration confirmation must validate against the JSON Schema"
        assert observed == set(event_types)
        print(
            f"OK: {count} mensagens Java validadas no schema; promoção com entrega única; "
            f"registrationId={registration_id}"
        )


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--notices", action="store_true")
    args = parser.parse_args()
    factory = asyncio.SelectorEventLoop if os.name == "nt" else asyncio.new_event_loop
    try:
        asyncio.run(main(args.notices), loop_factory=factory)
    except Exception:
        print("FALHA: contrato real ou promoção não validado; conteúdo sensível omitido")
        raise SystemExit(1) from None
