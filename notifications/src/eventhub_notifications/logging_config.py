import json
import logging
from contextvars import ContextVar
from datetime import UTC, datetime

context = ContextVar("notification_context", default=None)
log = logging.getLogger("eventhub.notifications")


class JsonFormatter(logging.Formatter):
    def format(self, record):
        return json.dumps(
            {
                "@timestamp": datetime.now(UTC).isoformat(),
                "service": "notifications",
                "level": record.levelname,
                "message": record.getMessage(),
                **(context.get() or {}),
            },
            ensure_ascii=False,
        )


def configure_logging():
    handler = logging.StreamHandler()
    handler.setFormatter(JsonFormatter())
    log.handlers = [handler]
    log.setLevel(logging.INFO)
    log.propagate = False
    for name in ("uvicorn", "uvicorn.error"):
        server_log = logging.getLogger(name)
        server_log.handlers = [handler]
        server_log.setLevel(logging.INFO)
        server_log.propagate = False
    # Client/engine exception text may contain URLs, credentials or response bodies.
    for name in ("httpx", "httpcore", "aio_pika", "aiormq", "sqlalchemy", "uvicorn.access"):
        logger = logging.getLogger(name)
        logger.handlers = [logging.NullHandler()]
        logger.propagate = False
