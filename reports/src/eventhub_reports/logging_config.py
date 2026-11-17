import logging
import sys

import structlog

log = structlog.get_logger("reports")


def service_context(logger, method, event):
    event["service"] = "reports"
    return event


def sanitize_server_log(logger, method, event):
    event.pop("exc_info", None)
    event.pop("stack_info", None)
    record = event.get("_record")
    if record is not None and record.exc_info:
        event["event"] = "server_failure"
    return event


def configure_logging():
    structlog.configure(
        processors=[
            structlog.contextvars.merge_contextvars,
            service_context,
            structlog.processors.add_log_level,
            structlog.processors.TimeStamper(fmt="iso", key="@timestamp"),
            structlog.processors.JSONRenderer(),
        ],
        logger_factory=structlog.WriteLoggerFactory(),
        cache_logger_on_first_use=False,
    )
    server_handler = logging.StreamHandler(sys.stdout)
    server_handler.setFormatter(
        structlog.stdlib.ProcessorFormatter(
            foreign_pre_chain=[
                structlog.contextvars.merge_contextvars,
                service_context,
                structlog.processors.add_log_level,
                structlog.processors.TimeStamper(fmt="iso", key="@timestamp"),
            ],
            processors=[
                sanitize_server_log,
                structlog.stdlib.ProcessorFormatter.remove_processors_meta,
                structlog.processors.JSONRenderer(),
            ],
        )
    )
    server_logger = logging.getLogger("uvicorn.error")
    server_logger.handlers = [server_handler]
    server_logger.setLevel(logging.INFO)
    server_logger.propagate = False
    # Dependency exceptions can contain URLs, credentials and message bodies.
    for name in ("aio_pika", "aiormq", "sqlalchemy", "httpx", "httpcore", "uvicorn.access"):
        dependency = logging.getLogger(name)
        dependency.handlers = [logging.NullHandler()]
        dependency.propagate = False
