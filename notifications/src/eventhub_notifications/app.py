import asyncio
import sys
from contextlib import asynccontextmanager, suppress

import httpx
from fastapi import FastAPI
from fastapi.responses import JSONResponse

from .config import Settings
from .db import Repository, make_engine
from .delivery import DeliveryService
from .keycloak import KeycloakClient
from .logging_config import configure_logging, log
from .messaging import Worker


@asynccontextmanager
async def lifespan(app):
    configure_logging()
    try:
        settings = Settings.from_env()
    except Exception:
        # Pydantic's default error text includes input values; never emit it for configuration secrets.
        log.error("Configuração inválida; verifique as variáveis obrigatórias")
        raise RuntimeError("INVALID_CONFIGURATION") from None
    engine = make_engine(settings)
    timeout = httpx.Timeout(settings.http_timeout, connect=2)
    async with httpx.AsyncClient(timeout=timeout, follow_redirects=False) as http:
        repo = Repository(engine)
        keycloak = KeycloakClient(
            http,
            settings.keycloak_base_url,
            settings.keycloak_realm,
            settings.keycloak_client_id,
            settings.keycloak_client_secret.get_secret_value(),
        )
        worker = Worker(settings, DeliveryService(repo, keycloak))
        app.state.repository = repo
        app.state.worker = worker
        task = asyncio.create_task(worker.run())
        try:
            yield
        finally:
            # Cancellation rolls back in-flight DB work; unacked messages return when the channel closes.
            worker.ready = False
            task.cancel()
            with suppress(asyncio.CancelledError):
                await task
            await engine.dispose()


def create_app():
    app = FastAPI(
        title="EventHub Notificações", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None
    )

    @app.get("/health")
    async def health():
        repo = getattr(app.state, "repository", None)
        worker = getattr(app.state, "worker", None)
        try:
            ready = bool(
                repo and worker and worker.healthy() and await asyncio.wait_for(repo.healthy(), timeout=3)
            )
        except Exception:
            ready = False
        return JSONResponse({"status": "UP" if ready else "DOWN"}, status_code=200 if ready else 503)

    return app


# Psycopg async requires a selector loop on Windows; uvicorn's module entry is used by Docker/Linux.
if sys.platform == "win32":
    asyncio.set_event_loop_policy(asyncio.WindowsSelectorEventLoopPolicy())

app = create_app()
