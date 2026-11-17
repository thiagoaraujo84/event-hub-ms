import asyncio
import sys

from alembic import context
from eventhub_notifications.config import Settings
from eventhub_notifications.db import make_engine
from eventhub_notifications.models import metadata


def run_migrations(connection):
    context.configure(connection=connection, target_metadata=metadata)
    with context.begin_transaction():
        context.run_migrations()


async def migrate():
    try:
        settings = Settings.from_env()
    except Exception:
        raise RuntimeError("INVALID_CONFIGURATION") from None
    engine = make_engine(settings)
    try:
        async with engine.connect() as connection:
            await connection.run_sync(run_migrations)
    finally:
        await engine.dispose()


if context.is_offline_mode():
    context.configure(dialect_name="postgresql", target_metadata=metadata, literal_binds=True)
    with context.begin_transaction():
        context.run_migrations()
else:
    if sys.platform == "win32":
        asyncio.set_event_loop_policy(asyncio.WindowsSelectorEventLoopPolicy())
    asyncio.run(migrate())
