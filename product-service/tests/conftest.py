"""Shared pytest harness: a Postgres container and a FastAPI TestClient.

The app settings are read at import time (app.core.config builds `settings`
and app.db.session builds the engine), so the DB_* variables MUST be set
before any `app.*` module is imported. For that reason nothing under `app`
is imported at module level in this file.
"""

import os
import uuid
from collections.abc import Callable, Iterator

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import Engine
from testcontainers.postgres import PostgresContainer

POSTGRES_IMAGE = "postgres:16-alpine"


@pytest.fixture(scope="session")
def postgres_container() -> Iterator[PostgresContainer]:
    with PostgresContainer(POSTGRES_IMAGE, driver=None) as container:
        yield container


@pytest.fixture(scope="session")
def app_env(postgres_container: PostgresContainer) -> None:
    os.environ["DB_HOST"] = postgres_container.get_container_host_ip()
    os.environ["DB_PORT"] = str(postgres_container.get_exposed_port(5432))
    os.environ["DB_NAME"] = postgres_container.dbname
    os.environ["DB_USER"] = postgres_container.username
    os.environ["DB_PASSWORD"] = postgres_container.password
    os.environ["ENABLE_SEED"] = "false"


@pytest.fixture(scope="session")
def engine(app_env: None) -> Engine:
    from app.db.session import engine

    return engine


@pytest.fixture(scope="session")
def app(app_env: None):
    from app.main import app

    return app


@pytest.fixture(scope="session")
def client(app) -> Iterator[TestClient]:
    # The context manager runs the lifespan: init_db() creates the schema
    # exactly as the real service does, and the shared httpx client is built
    # (it is never used because authentication is overridden in tests).
    with TestClient(app) as test_client:
        yield test_client


@pytest.fixture
def act_as(app) -> Iterator[Callable[..., None]]:
    """Override authentication so a test can act as a user with given roles."""
    from app.schemas.auth import AuthenticatedUser
    from app.security.dependencies import get_current_user

    def _act_as(*roles: str, user_id: uuid.UUID | None = None) -> None:
        user = AuthenticatedUser(
            userId=user_id or uuid.uuid4(),
            username="test-user",
            email="test-user@example.com",
            roles=list(roles),
        )

        async def _fake_current_user() -> AuthenticatedUser:
            return user

        app.dependency_overrides[get_current_user] = _fake_current_user

    yield _act_as
    app.dependency_overrides.pop(get_current_user, None)
