import json
import logging

import structlog

from eventhub_reports.logging_config import configure_logging


def test_application_and_server_emit_json_without_exception_details(capsys, monkeypatch):
    server_logger = logging.getLogger("uvicorn.error")
    monkeypatch.setattr(server_logger, "handlers", server_logger.handlers.copy())
    monkeypatch.setattr(server_logger, "propagate", server_logger.propagate)
    monkeypatch.setattr(server_logger, "level", server_logger.level)
    configure_logging()
    structlog.contextvars.bind_contextvars(correlationId="test-correlation")
    structlog.get_logger("reports").info("projection_processed")
    try:
        raise ValueError("private-value")
    except ValueError:
        logging.getLogger("uvicorn.error").exception("server_failure")
    captured = capsys.readouterr()
    entries = [json.loads(line) for line in (captured.out + captured.err).splitlines()]
    assert len(entries) == 2
    assert all(entry["service"] == "reports" for entry in entries)
    assert all(entry["correlationId"] == "test-correlation" for entry in entries)
    assert "private-value" not in captured.out + captured.err
    structlog.contextvars.clear_contextvars()
