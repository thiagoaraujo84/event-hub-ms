"""Controlled replay of actual Java events, restricted to the isolated S10 acceptance workflow."""

import asyncio
import json
import subprocess
import time
from types import SimpleNamespace
from uuid import uuid4

import aio_pika
import httpx
from eventhub_reports.messaging import QUEUE, RETRY_EXCHANGE, Worker
from sqlalchemy import URL, text
from sqlalchemy.ext.asyncio import create_async_engine


async def connect(env):
    return await aio_pika.connect(
        host="localhost",
        port=5672,
        login=env["RABBITMQ_USER"],
        password=env["RABBITMQ_PASSWORD"],
        timeout=5,
    )


def queue_state(env):
    with httpx.Client(timeout=5) as http:
        response = http.get(
            "http://localhost:15672/api/queues/%2F/" + QUEUE,
            auth=(env["RABBITMQ_USER"], env["RABBITMQ_PASSWORD"]),
        )
        if response.status_code != 200:
            raise RuntimeError("BROKER_QUEUE_STATE_UNAVAILABLE")
        return response.json()


async def replay_payment_first(env, env_file, compose, registration, on_orphan):
    stage_name = "reports.events.acceptance." + uuid4().hex
    checkpoint = env_file.parent / (stage_name + ".json")
    checkpoint.write_text(json.dumps({"stagingQueue": stage_name}), encoding="utf-8")
    transfer = Worker(SimpleNamespace(publish_timeout=5), None, None).transfer
    engine = create_async_engine(
        URL.create(
            "postgresql+psycopg",
            username="reports",
            password=env["REPORTS_DB_PASSWORD"],
            host="localhost",
            port=int(env.get("POSTGRES_PORT", 5432)),
            database="reports",
        ),
        hide_parameters=True,
    )
    records = []
    try:
        async with await connect(env) as connection:
            channel = await connection.channel(
                publisher_confirms=True, on_return_raises=True
            )
            source = await channel.get_queue(QUEUE)
            stage = await channel.declare_queue(stage_name, durable=True)
            await stage.bind(RETRY_EXCHANGE, stage_name)
            required = {
                "activity.published.v1",
                "registration.created.v1",
                "registration.confirmed.v1",
                "payment.approved.v1",
            }
            observed = set()
            try:
                deadline = time.monotonic() + 60
                while observed != required:
                    incoming = await source.get(fail=False)
                    if incoming is None:
                        if time.monotonic() >= deadline:
                            raise RuntimeError("JAVA_EVENTS_NOT_OBSERVED")
                        await asyncio.sleep(0.1)
                        continue
                    document = json.loads(incoming.body)
                    payload = document["payload"]
                    if (
                        payload.get("registrationId") == registration["id"]
                        or document["type"] == "activity.published.v1"
                        and payload.get("activityId") == registration["activityId"]
                    ):
                        observed.add(document["type"])
                    # Keep a durable copy before acknowledging any original delivery.
                    await transfer(channel, incoming, stage_name, 0)
                    await incoming.ack()
                while True:
                    incoming = await source.get(fail=False)
                    if incoming is None:
                        break
                    await transfer(channel, incoming, stage_name, 0)
                    await incoming.ack()
                while True:
                    incoming = await stage.get(fail=False)
                    if incoming is None:
                        break
                    records.append(incoming)
                checkpoint.write_text(
                    json.dumps(
                        {
                            "stagingQueue": stage_name,
                            "events": [json.loads(message.body) for message in records],
                        },
                        indent=2,
                    ),
                    encoding="utf-8",
                )
                approved = next(
                    message
                    for message in records
                    if json.loads(message.body)["type"] == "payment.approved.v1"
                    and json.loads(message.body)["payload"]["registrationId"]
                    == registration["id"]
                )
                await transfer(channel, approved, QUEUE, 0)
                await approved.ack()
                await asyncio.to_thread(
                    subprocess.run,
                    [*compose, "start", "reports"],
                    check=True,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                )
                deadline = time.monotonic() + 60
                while True:
                    async with engine.connect() as database:
                        exists = await database.scalar(
                            text(
                                "SELECT EXISTS (SELECT 1 FROM payment_projection "
                                "WHERE registration_id = CAST(:id AS uuid))"
                            ),
                            {"id": registration["id"]},
                        )
                        registered = await database.scalar(
                            text(
                                "SELECT EXISTS (SELECT 1 FROM registration_projection "
                                "WHERE registration_id = CAST(:id AS uuid))"
                            ),
                            {"id": registration["id"]},
                        )
                    if exists:
                        assert not registered
                        break
                    if time.monotonic() >= deadline:
                        raise RuntimeError("ORPHAN_PAYMENT_NOT_PROJECTED")
                    await asyncio.sleep(0.1)
                await asyncio.to_thread(on_orphan)
                print(
                    "OK pagamento Java projetado antes da inscrição, sem confirmar nem contar vínculo ausente"
                )
                # Apply confirmation before creation as well, retaining the independent aggregate versions.
                priority = {
                    "activity.published.v1": 0,
                    "registration.confirmed.v1": 1,
                    "registration.created.v1": 2,
                }
                for incoming in sorted(
                    records,
                    key=lambda message: priority.get(
                        json.loads(message.body)["type"], 3
                    ),
                ):
                    if not incoming.processed:
                        await transfer(channel, incoming, QUEUE, 0)
                        await incoming.ack()
            finally:
                # On failure, restore held deliveries after confirmed publication. The durable stage is retained.
                for incoming in records:
                    if not incoming.processed:
                        await transfer(channel, incoming, QUEUE, 0)
                        await incoming.ack()
                while True:
                    incoming = await stage.get(fail=False)
                    if incoming is None:
                        break
                    await transfer(channel, incoming, QUEUE, 0)
                    await incoming.ack()
    finally:
        await engine.dispose()
    return records


async def replay_duplicates(env, records):
    before = await asyncio.to_thread(queue_state, env)
    expected_acks = before.get("message_stats", {}).get("ack", 0) + 2 * len(records)
    transfer = Worker(SimpleNamespace(publish_timeout=5), None, None).transfer
    async with await connect(env) as connection:
        channel = await connection.channel(
            publisher_confirms=True, on_return_raises=True
        )
        for incoming in records:
            for _ in range(2):
                await transfer(channel, incoming, QUEUE, 0)
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        current = await asyncio.to_thread(queue_state, env)
        if (
            current.get("message_stats", {}).get("ack", 0) >= expected_acks
            and current.get("messages_ready", 0) == 0
            and current.get("messages_unacknowledged", 0) == 0
        ):
            return
        await asyncio.sleep(0.5)
    raise RuntimeError("DUPLICATE_DELIVERIES_NOT_ACKNOWLEDGED")
