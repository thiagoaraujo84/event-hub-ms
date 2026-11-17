import asyncio
import sys
from pathlib import Path

import uvicorn
from alembic.config import Config

from alembic import command
from eventhub_reports.config import Settings
from eventhub_reports.logging_config import configure_logging

if __name__ == "__main__":
    if sys.platform == "win32":
        asyncio.set_event_loop_policy(asyncio.WindowsSelectorEventLoopPolicy())
    configure_logging()
    try:
        settings = Settings.from_env()
    except Exception:
        raise RuntimeError("INVALID_CONFIGURATION") from None
    migration = Config(str(Path(__file__).resolve().parents[2] / "alembic.ini"))
    migration.attributes["database_url"] = settings.database_url()
    command.upgrade(migration, "head")
    uvicorn.run("eventhub_reports.app:app", host="0.0.0.0", port=8080, log_config=None, access_log=False)
