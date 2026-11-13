"""Child used only by crash-window integration tests. Pauses until its parent terminates it."""

import asyncio
import json
import sys
import time

import aio_pika
import sqlalchemy as sa

from eventhub_notifications.config import Settings
from eventhub_notifications.db import Repository, make_engine
from eventhub_notifications.delivery import DeliveryService
from eventhub_notifications.keycloak import ResolutionError
from eventhub_notifications.messaging import Consumer, Worker, declare_topology


async def main(phase):
    settings = Settings.from_env()
    engine = make_engine(settings)
    repo = Repository(engine)
    commits = 0

    if phase == "before_commit":

        @sa.event.listens_for(engine.sync_engine, "commit")
        def before_commit(_connection):
            nonlocal commits
            commits += 1
            # First transaction records STARTED; second is actual Repository.complete().
            if commits == 2:
                print("FAULT_WINDOW", flush=True)
                while True:
                    time.sleep(1)

    class Resolver:
        async def resolve(self, _participant_id):
            if phase == "after_publish_before_ack":
                raise ResolutionError("KEYCLOAK_UNAVAILABLE")
            return "recipient@example.invalid"

    class AckGate:
        def __init__(self, original):
            self.original = original

        def __getattr__(self, name):
            return getattr(self.original, name)

        async def ack(self):
            # Repository commit or publisher confirm has completed, but the real broker still has no ACK.
            print("FAULT_WINDOW", flush=True)
            await asyncio.Event().wait()

    connection = await aio_pika.connect(
        host=settings.rabbitmq_host,
        port=settings.rabbitmq_port,
        login=settings.rabbitmq_user,
        password=settings.rabbitmq_password.get_secret_value(),
        timeout=5,
    )
    async with connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        queue = await declare_topology(channel, settings.retry_delays_ms)
        message = await queue.get(timeout=10)
        worker = Worker(settings, None)

        async def transfer(original, destination, retry_index):
            await worker.transfer(channel, original, destination, retry_index)

        consumer = Consumer(DeliveryService(repo, Resolver()), transfer)
        await consumer.handle(message if phase == "before_commit" else AckGate(message))
    await engine.dispose()


if __name__ == "__main__":
    # Reading stdin lets the parent synchronize startup without writing any credential/event file.
    json.loads(sys.stdin.read())
    factory = asyncio.SelectorEventLoop if sys.platform == "win32" else asyncio.new_event_loop
    asyncio.run(main(sys.argv[1]), loop_factory=factory)
