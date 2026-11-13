from uuid import uuid4

import sqlalchemy as sa
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.ext.asyncio import create_async_engine

from .models import attempt, delivery, processed

REVISION = "s6_001"


def make_engine(settings):
    # Hide parameters as a second line of defense; never log exception strings from this layer.
    return create_async_engine(
        settings.database_url(), pool_pre_ping=True, hide_parameters=True, connect_args={"connect_timeout": 3}
    )


class Repository:
    def __init__(self, engine):
        self.engine = engine

    async def healthy(self):
        try:
            async with self.engine.connect() as connection:
                revision = await connection.scalar(sa.text("SELECT version_num FROM alembic_version"))
                return revision == REVISION
        except Exception:
            return False

    async def begin(self, event, retry_index):
        async with self.engine.begin() as conn:
            if await conn.scalar(
                sa.select(processed.c.message_id).where(processed.c.message_id == event.messageId)
            ):
                return None
            await conn.execute(
                insert(delivery)
                .values(
                    message_id=event.messageId,
                    event_type=event.type,
                    registration_id=event.payload.registrationId,
                    activity_id=event.payload.activityId,
                    participant_id=event.payload.participantId,
                    correlation_id=event.correlationId,
                    aggregate_version=event.aggregateVersion,
                    occurred_at=event.occurredAt,
                    state="PENDING",
                )
                .on_conflict_do_nothing()
            )
            state = await self._lock(conn, event.messageId)
            if state == "DELIVERED":
                return None
            attempt_id = uuid4()
            await conn.execute(
                attempt.insert().values(
                    id=attempt_id, message_id=event.messageId, retry_index=retry_index, result="STARTED"
                )
            )
            return attempt_id

    @staticmethod
    async def _lock(conn, message_id):
        return (
            await conn.execute(
                sa.select(delivery.c.state).where(delivery.c.message_id == message_id).with_for_update()
            )
        ).scalar_one()

    async def complete(self, message_id, attempt_id):
        async with self.engine.begin() as conn:
            state = await self._lock(conn, message_id)
            if state == "DELIVERED":
                result = "DUPLICATE"
            else:
                await conn.execute(
                    delivery.update()
                    .where(delivery.c.message_id == message_id)
                    .values(state="DELIVERED", delivered_at=sa.func.now(), updated_at=sa.func.now())
                )
                await conn.execute(processed.insert().values(message_id=message_id))
                result = "SUCCEEDED"
            await conn.execute(
                attempt.update()
                .where(attempt.c.id == attempt_id)
                .values(result=result, finished_at=sa.func.now())
            )

    async def fail(self, message_id, attempt_id, code, final):
        async with self.engine.begin() as conn:
            state = await self._lock(conn, message_id)
            already_done = state == "DELIVERED"
            await conn.execute(
                attempt.update()
                .where(attempt.c.id == attempt_id)
                .values(
                    result="DUPLICATE" if already_done else "FAILED",
                    failure_code=code,
                    finished_at=sa.func.now(),
                )
            )
            if not already_done:
                await conn.execute(
                    delivery.update()
                    .where(delivery.c.message_id == message_id)
                    .values(
                        state="DEAD_LETTER_PENDING" if final else "RETRY_PENDING", updated_at=sa.func.now()
                    )
                )
            return already_done

    async def mark_dead(self, message_id):
        async with self.engine.begin() as conn:
            await conn.execute(
                delivery.update()
                .where(delivery.c.message_id == message_id, delivery.c.state == "DEAD_LETTER_PENDING")
                .values(state="DEAD_LETTERED", updated_at=sa.func.now())
            )
