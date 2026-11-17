import asyncio
from functools import partial
from uuid import UUID

import aio_pika
import structlog
from sqlalchemy.exc import SQLAlchemyError

from eventhub_reports.events import BINDINGS, InvalidEvent
from eventhub_reports.logging_config import log
from eventhub_reports.projections import apply_event

QUEUE = "reports.events"
DLQ = QUEUE + ".dlq"
RETRY_EXCHANGE = QUEUE + ".retry"


def next_destination(attempt):
    if type(attempt) is not int or not 0 <= attempt <= 3:
        raise ValueError("INVALID_RETRY_INDEX")
    return f"{QUEUE}.retry.{attempt + 1}" if attempt < 3 else DLQ


async def declare_topology(channel, delays):
    queue = await channel.declare_queue(QUEUE, durable=True)
    for exchange, keys in BINDINGS.items():
        for key in keys:
            await queue.bind(exchange, key)
    retry = await channel.declare_exchange(RETRY_EXCHANGE, aio_pika.ExchangeType.DIRECT, durable=True)
    await queue.bind(retry, QUEUE)
    for index, delay in enumerate(delays, 1):
        retry_queue = await channel.declare_queue(
            f"{QUEUE}.retry.{index}",
            durable=True,
            arguments={
                "x-message-ttl": delay,
                "x-dead-letter-exchange": RETRY_EXCHANGE,
                "x-dead-letter-routing-key": QUEUE,
            },
        )
        await retry_queue.bind(retry, retry_queue.name)
    dlq = await channel.declare_queue(DLQ, durable=True)
    await dlq.bind(retry, DLQ)
    return queue


class Consumer:
    def __init__(self, decoder, process, transfer):
        self.decoder, self.process, self.transfer = decoder, process, transfer

    async def handle(self, message):
        structlog.contextvars.clear_contextvars()
        try:
            try:
                attempt = message.headers.get("x-attempt", 0)
                destination = next_destination(attempt)
                event = self.decoder.decode(message.body)
                origin_matches = event.event_type in BINDINGS.get(message.exchange, ())
                retry_matches = message.exchange == RETRY_EXCHANGE and message.routing_key == QUEUE
                if event.message_id != str(UUID(message.message_id)) or not (
                    retry_matches or (origin_matches and message.routing_key == event.event_type)
                ):
                    raise InvalidEvent()
            except (InvalidEvent, ValueError, TypeError):
                log.warning("invalid_event", service="reports")
                await self.transfer(message, DLQ, 3)
                await message.ack()
                return
            structlog.contextvars.bind_contextvars(
                service="reports",
                messageId=event.message_id,
                correlationId=event.correlation_id,
                **(
                    {"registrationId": event.payload["registrationId"]}
                    if "registrationId" in event.payload
                    else {}
                ),
            )
            try:
                recorded = await self.process(event)
                log.info("projection_processed", newMessage=recorded)
            except SQLAlchemyError:
                log.warning("projection_retry", destination=destination)
                await self.transfer(message, destination, min(attempt + 1, 3))
            await message.ack()
        finally:
            structlog.contextvars.clear_contextvars()


class Worker:
    def __init__(self, settings, engine, decoder):
        self.settings, self.engine, self.decoder = settings, engine, decoder
        self.ready = False
        self.connection = None
        self.channel = None

    async def transfer(self, channel, message, destination, attempt):
        outgoing = aio_pika.Message(
            body=message.body,
            headers={**message.headers, "x-attempt": attempt},
            message_id=message.message_id,
            correlation_id=message.correlation_id,
            content_type=message.content_type or "application/json",
            type=message.type,
            delivery_mode=aio_pika.DeliveryMode.PERSISTENT,
            timestamp=message.timestamp,
        )
        exchange = await channel.get_exchange(RETRY_EXCHANGE, ensure=False)
        await exchange.publish(
            outgoing, routing_key=destination, mandatory=True, timeout=self.settings.publish_timeout
        )

    async def run(self):
        delay = 1
        while True:
            try:
                self.connection = await aio_pika.connect(
                    host=self.settings.rabbitmq_host,
                    port=self.settings.rabbitmq_port,
                    login=self.settings.rabbitmq_user,
                    password=self.settings.rabbitmq_password.get_secret_value(),
                    timeout=5,
                )
                async with self.connection:
                    self.channel = await self.connection.channel(
                        publisher_confirms=True, on_return_raises=True
                    )
                    await self.channel.set_qos(prefetch_count=self.settings.consumer_prefetch)
                    queue = await declare_topology(self.channel, self.settings.retry_delays_ms)
                    consumer = Consumer(
                        self.decoder, partial(apply_event, self.engine), partial(self.transfer, self.channel)
                    )
                    self.ready = True
                    delay = 1
                    async with queue.iterator() as iterator:
                        async for message in iterator:
                            await consumer.handle(message)
            except asyncio.CancelledError:
                raise
            except Exception:
                log.error("consumer_reconnect", service="reports")
            finally:
                self.ready = False
                if self.connection is not None and not self.connection.is_closed:
                    try:
                        await self.connection.close()
                    except Exception:
                        log.error("consumer_close_failed", service="reports")
            await asyncio.sleep(delay)
            delay = min(delay * 2, 30)

    def healthy(self):
        return bool(
            self.ready
            and self.connection
            and not self.connection.is_closed
            and self.channel
            and not self.channel.is_closed
        )
