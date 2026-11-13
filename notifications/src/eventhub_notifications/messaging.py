import asyncio
from functools import partial

import aio_pika
from pydantic import ValidationError

from .keycloak import ResolutionError
from .logging_config import context, log
from .schemas import Created, registration_event

EXCHANGE = "registrations.events"
QUEUE = "notifications.registrations"
DLQ = QUEUE + ".dlq"
# Exchange direta própria do retry, da DLQ e da volta das filas de retry (ADR-003): o usuário do serviço não
# tem acesso à exchange padrão, que deixaria entregar em qualquer fila. A chave é o nome da fila de destino.
RETRY_EXCHANGE = QUEUE + ".retry"
ROUTING_KEY = "registration.confirmed.v1"
ROUTING_KEYS = (ROUTING_KEY, "registration.created.v1", "registration.cancelled.v1")


def next_destination(attempt):
    if type(attempt) is not int or not 0 <= attempt <= 3:
        raise ValueError("INVALID_RETRY_INDEX")
    return f"{QUEUE}.retry.{attempt + 1}" if attempt < 3 else DLQ


async def declare_topology(channel, delays):
    # `registrations.events` é criada pelo provisionamento do broker (infra/rabbitmq/provision.sh): o serviço
    # só liga a fila a ela, porque o usuário `notifications` não pode declarar exchange alheia (FR-034 da S4).
    queue = await channel.declare_queue(QUEUE, durable=True)
    for routing_key in ROUTING_KEYS:
        await queue.bind(EXCHANGE, routing_key)
    retry = await channel.declare_exchange(RETRY_EXCHANGE, aio_pika.ExchangeType.DIRECT, durable=True)
    await queue.bind(retry, QUEUE)
    for index, delay in enumerate(delays, 1):
        retry_queue = await channel.declare_queue(
            f"{QUEUE}.retry.{index}",
            durable=True,
            arguments={
                "x-message-ttl": delay,
                # o broker exige `write` na exchange de dead-letter ao declarar a fila
                "x-dead-letter-exchange": RETRY_EXCHANGE,
                "x-dead-letter-routing-key": QUEUE,
            },
        )
        await retry_queue.bind(retry, retry_queue.name)
    dlq = await channel.declare_queue(DLQ, durable=True)
    await dlq.bind(retry, DLQ)
    return queue


class Consumer:
    def __init__(self, service, transfer):
        self.service = service
        self.transfer = transfer

    async def handle(self, message):
        token = context.set({})
        try:
            try:
                retry_index = message.headers.get("x-attempt", 0)
                destination = next_destination(retry_index)
                event = registration_event.validate_json(message.body)
                if (
                    event.aggregateId != event.payload.registrationId
                    or str(event.messageId) != message.message_id
                ):
                    raise ValueError("INVALID_MESSAGE_ID")
                # TTL queues return through the retry exchange with the main queue's name as routing key.
                if message.routing_key not in (event.type, QUEUE):
                    raise ValueError("UNSUPPORTED_ROUTING_KEY")
            except (ValidationError, ValueError, TypeError):
                log.warning("Mensagem inválida encaminhada à DLQ")
                await self.transfer(message, DLQ, 3)
                await message.ack()
                return
            context.set(
                {
                    "messageId": str(event.messageId),
                    "correlationId": str(event.correlationId),
                    "registrationId": str(event.payload.registrationId),
                    "type": event.type,
                }
            )
            if isinstance(event, Created) and event.payload.status != "WAITLISTED":
                log.info("Criação reconhecida sem aviso para este estado")
                await message.ack()
                return
            try:
                await self.service.process(event, retry_index)
            except ResolutionError:
                await self.transfer(message, destination, min(retry_index + 1, 3))
                if destination == DLQ:
                    await self.service.mark_dead(event.messageId)
                    log.error("Tentativas esgotadas; mensagem na DLQ")
            await message.ack()
        finally:
            context.reset(token)


class Worker:
    def __init__(self, settings, service):
        self.settings = settings
        self.service = service
        self.ready = False
        self.connection = None

    async def transfer(self, channel, message, destination, attempt):
        headers = dict(message.headers)
        headers["x-attempt"] = attempt
        outgoing = aio_pika.Message(
            body=message.body,
            headers=headers,
            message_id=message.message_id,
            correlation_id=message.correlation_id,
            content_type=message.content_type or "application/json",
            delivery_mode=aio_pika.DeliveryMode.PERSISTENT,
            type=message.type,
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
                    channel = await self.connection.channel(publisher_confirms=True, on_return_raises=True)
                    await channel.set_qos(prefetch_count=self.settings.consumer_prefetch)
                    queue = await declare_topology(channel, self.settings.retry_delays_ms)
                    consumer = Consumer(self.service, partial(self.transfer, channel))
                    self.ready = True
                    delay = 1
                    async with queue.iterator() as iterator:
                        async for message in iterator:
                            # Sequential processing simplifies shutdown; replicas can scale out.
                            await consumer.handle(message)
            except asyncio.CancelledError:
                raise
            except Exception:
                # Closing the channel requeues unacked deliveries. Never expose raw dependency exceptions.
                log.error("Consumidor interrompido; reconexão agendada")
            finally:
                self.ready = False
                if self.connection is not None and not self.connection.is_closed:
                    try:
                        await self.connection.close()
                    except Exception:
                        log.error("Falha ao fechar conexão; reconexão agendada")
            await asyncio.sleep(delay)
            delay = min(delay * 2, 30)

    def healthy(self):
        return self.ready and self.connection is not None and not self.connection.is_closed
