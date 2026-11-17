import asyncio
from contextlib import asynccontextmanager, suppress
from typing import Annotated
from uuid import UUID, uuid4

import structlog
from fastapi import Depends, FastAPI, HTTPException, Query, Request
from fastapi.encoders import jsonable_encoder
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from sqlalchemy.exc import SQLAlchemyError

from eventhub_reports.auth import AuthenticationError, TokenVerifier
from eventhub_reports.config import Settings
from eventhub_reports.db import EventNotFound, Repository, make_engine
from eventhub_reports.events import EventDecoder
from eventhub_reports.logging_config import configure_logging, log
from eventhub_reports.messaging import Worker


@asynccontextmanager
async def lifespan(app):
    configure_logging()
    try:
        settings = Settings.from_env()
        decoder = EventDecoder(settings.contracts_dir)
        engine = make_engine(settings)
    except Exception:
        log.error("invalid_configuration", service="reports")
        raise RuntimeError("INVALID_CONFIGURATION") from None
    app.state.repository = Repository(engine)
    app.state.verifier = TokenVerifier(settings.jwt_issuer, settings.jwt_jwk_set_uri)
    worker = Worker(settings, engine, decoder)
    app.state.worker = worker
    task = asyncio.create_task(worker.run())
    try:
        yield
    finally:
        worker.ready = False
        task.cancel()
        with suppress(asyncio.CancelledError):
            await task
        await engine.dispose()


def problem(status, errors=None):
    titles = {
        400: "Requisição inválida",
        401: "Autenticação necessária",
        403: "Acesso negado",
        404: "Recurso não encontrado",
        503: "Serviço temporariamente indisponível",
    }
    return JSONResponse(
        {
            "type": "about:blank",
            "title": titles[status],
            "status": status,
            **({"errors": errors} if errors else {}),
        },
        status_code=status,
        media_type="application/problem+json",
        headers={"WWW-Authenticate": "Bearer"} if status == 401 else None,
    )


async def organizer(request: Request):
    authorization = request.headers.get("Authorization", "").split()
    if len(authorization) != 2 or authorization[0].lower() != "bearer":
        raise AuthenticationError()
    verifier = getattr(request.app.state, "verifier", None)
    if verifier is None:
        raise AuthenticationError(503)
    claims = await verifier.verify(authorization[1])
    realm_access = claims.get("realm_access")
    roles = realm_access.get("roles", []) if isinstance(realm_access, dict) else []
    if not isinstance(roles, list) or "ORGANIZER" not in roles:
        raise HTTPException(403)
    return claims


def create_app():
    app = FastAPI(
        title="EventHub Relatórios", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None
    )

    @app.middleware("http")
    async def correlation(request, call_next):
        try:
            correlation_id = str(UUID(request.headers.get("X-Correlation-Id", "")))
        except ValueError:
            correlation_id = str(uuid4())
        structlog.contextvars.clear_contextvars()
        structlog.contextvars.bind_contextvars(service="reports", correlationId=correlation_id)
        try:
            response = await call_next(request)
            response.headers["X-Correlation-Id"] = correlation_id
            response.headers["Cache-Control"] = "no-store"
            return response
        finally:
            structlog.contextvars.clear_contextvars()

    @app.exception_handler(RequestValidationError)
    async def invalid_request(request, exception):
        errors = [
            {"field": ".".join(str(part) for part in error["loc"][1:]), "message": "Valor inválido"}
            for error in exception.errors()
        ]
        return problem(400, errors)

    @app.exception_handler(HTTPException)
    async def http_error(request, exception):
        return problem(exception.status_code)

    @app.exception_handler(AuthenticationError)
    async def authentication_error(request, exception):
        return problem(exception.status)

    @app.exception_handler(EventNotFound)
    async def missing_event(request, exception):
        return problem(404)

    @app.exception_handler(SQLAlchemyError)
    async def unavailable(request, exception):
        log.error("database_unavailable")
        return problem(503)

    @app.get("/api/reports/events/{event_id}")
    async def report(
        request: Request,
        event_id: UUID,
        claims: Annotated[dict, Depends(organizer)],
        limit: int = Query(default=50, ge=1, le=100),
        offset: int = Query(default=0, ge=0),
    ):
        result = await app.state.repository.report(str(event_id), claims["sub"], limit, offset)
        log.info("report_generated", eventId=str(event_id))
        return JSONResponse(jsonable_encoder(result))

    @app.get("/health")
    async def health():
        repository = getattr(app.state, "repository", None)
        worker = getattr(app.state, "worker", None)
        try:
            ready = bool(
                repository
                and worker
                and worker.healthy()
                and await asyncio.wait_for(repository.healthy(), timeout=3)
            )
        except Exception:
            ready = False
        return JSONResponse({"status": "UP" if ready else "DOWN"}, status_code=200 if ready else 503)

    return app


app = create_app()
