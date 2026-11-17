import asyncio
import os
import sys

from sqlalchemy.ext.asyncio import create_async_engine

from alembic import context
from eventhub_reports.models import metadata


def run_migrations(connection):
    context.configure(connection=connection, target_metadata=metadata)
    with context.begin_transaction():
        context.run_migrations()


async def migrate():
    database_url = context.config.attributes.get("database_url") or os.environ.get("REPORTS_DATABASE_URL")
    if not database_url:
        raise RuntimeError("REPORTS_DATABASE_URL_REQUIRED")
    engine = create_async_engine(database_url, hide_parameters=True)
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
