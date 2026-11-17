"""Disposable child paused at a transaction/ACK boundary for real crash tests."""

import asyncio
import os
import sys
import time
from functools import partial
from pathlib import Path

import aio_pika
import sqlalchemy as sa
from sqlalchemy.ext.asyncio import create_async_engine

from eventhub_reports.events import EventDecoder
from eventhub_reports.messaging import Consumer, Worker, declare_topology
from eventhub_reports.projections import apply_event

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts/events"


async def main(phase):
    database_options = (
        {"options": "-c search_path=missing_reports"} if phase == "after_publish_before_ack" else {}
    )
    engine = create_async_engine(
        os.environ["REPORTS_DATABASE_URL"], connect_args=database_options, hide_parameters=True
    )
    if phase == "before_commit":

        @sa.event.listens_for(engine.sync_engine, "commit")
        def pause_before_commit(connection):
            print("FAULT_WINDOW", flush=True)
            while True:
                time.sleep(1)

    class AckGate:
        def __init__(self, original):
            self.original = original

        def __getattr__(self, name):
            return getattr(self.original, name)

        async def ack(self):
            print("FAULT_WINDOW", flush=True)
            await asyncio.Event().wait()

    connection = await aio_pika.connect(
        host=os.environ["RABBITMQ_HOST"],
        port=int(os.environ["RABBITMQ_PORT"]),
        login=os.environ["RABBITMQ_USER"],
        password=os.environ["RABBITMQ_PASSWORD"],
        timeout=5,
    )
    async with connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        queue = await declare_topology(channel, (50, 100, 150))
        incoming = await queue.get(timeout=10)
        decoder = EventDecoder(CONTRACTS)

        # Only transfer uses the settings here; the real connection is established above.
        class Limits:
            publish_timeout = 5

        worker = Worker(Limits(), engine, decoder)
        consumer = Consumer(decoder, partial(apply_event, engine), partial(worker.transfer, channel))
        await consumer.handle(incoming if phase == "before_commit" else AckGate(incoming))
    await engine.dispose()


if __name__ == "__main__":
    factory = asyncio.SelectorEventLoop if sys.platform == "win32" else asyncio.new_event_loop
    asyncio.run(main(sys.argv[1]), loop_factory=factory)
