"""Explicit manual replay from this service's DLQ; never deletes files or queue definitions."""

import argparse
import asyncio

import aio_pika

from .config import Settings
from .messaging import DLQ, QUEUE, Worker


async def replay(count):
    settings = Settings.from_env()
    connection = await aio_pika.connect(
        host=settings.rabbitmq_host,
        port=settings.rabbitmq_port,
        login=settings.rabbitmq_user,
        password=settings.rabbitmq_password.get_secret_value(),
        timeout=5,
    )
    async with connection:
        channel = await connection.channel(publisher_confirms=True, on_return_raises=True)
        dlq = await channel.get_queue(DLQ)
        worker = Worker(settings, None)
        transferred = 0
        for _ in range(count):
            message = await dlq.get(fail=False, timeout=5)
            if message is None:
                break
            await worker.transfer(channel, message, QUEUE, 0)
            await message.ack()
            transferred += 1
        print(f"Mensagens transferidas da DLQ: {transferred}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Reprocessa explicitamente a DLQ de Notificações")
    parser.add_argument("--count", type=int, default=1)
    args = parser.parse_args()
    if not 1 <= args.count <= 100:
        parser.error("count deve estar entre 1 e 100")
    try:
        asyncio.run(replay(args.count))
    except Exception:
        print("FALHA: transferência não concluída; originais sem ACK permanecem recuperáveis")
        raise SystemExit(1) from None
