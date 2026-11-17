"""Configure structured logging before Uvicorn emits its first startup record."""

import uvicorn

from .logging_config import configure_logging

if __name__ == "__main__":
    configure_logging()
    uvicorn.run(
        "eventhub_notifications.app:app", host="0.0.0.0", port=8080, log_config=None, access_log=False
    )
