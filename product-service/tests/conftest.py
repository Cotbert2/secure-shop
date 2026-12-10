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


SERVICE_TOKEN = "s" * 40


@pytest.fixture
def service_headers(app_env, monkeypatch: pytest.MonkeyPatch) -> dict[str, str]:
    """Configure the internal service token and return matching headers."""
    from app.core.config import settings

    monkeypatch.setattr(settings, "PRODUCTS_SERVICE_TOKEN", SERVICE_TOKEN)
    return {"X-Service-Token": SERVICE_TOKEN}


@pytest.fixture
def make_product(engine: Engine, client: TestClient) -> Iterator[Callable[..., dict]]:
    """Insert products directly in the database; they are removed afterwards."""
    from decimal import Decimal

    from sqlalchemy import text
    from sqlalchemy.orm import Session

    from app.models.product import Product

    created: list[uuid.UUID] = []

    def _make_product(
        *,
        stock: int = 10,
        price: str = "12.50",
        name: str = "Mouse",
        active: bool = True,
        deleted: bool = False,
        sku: str | None = None,
    ) -> dict:
        from datetime import datetime, timezone

        with Session(engine) as session:
            product = Product(
                sku=sku or f"SKU-{uuid.uuid4().hex[:12]}",
                nombre=name,
                precio_venta=Decimal(price),
                stock=stock,
                stock_minimo=0,
                estado=active,
                fecha_eliminacion=datetime.now(timezone.utc) if deleted else None,
            )
            session.add(product)
            session.commit()
            created.append(product.id)
            return {
                "id": str(product.id),
                "sku": product.sku,
                "name": name,
                "price": price,
                "stock": stock,
            }

    yield _make_product

    if created:
        with engine.begin() as connection:
            connection.execute(
                text("DELETE FROM stock_movements WHERE product_id = ANY(:ids)"),
                {"ids": created},
            )
            connection.execute(
                text("DELETE FROM stock_reservations WHERE product_id = ANY(:ids)"),
                {"ids": created},
            )
            connection.execute(
                text("DELETE FROM products WHERE id = ANY(:ids)"),
                {"ids": created},
            )


USERS_TOKENS = {
    "good-token": {
        "userId": "7a1c2f0e-6a8b-4b53-9d7e-0f6c1d2e3a4b",
        "username": "jdoe",
        "email": "jdoe@example.com",
        "roles": ["CLIENTE"],
    },
}


@pytest.fixture
def users_service(client: TestClient, app) -> Iterator[list[str]]:
    """Replace the users client with a mock of GET /api/v1/auth/me.

    Yields the list of Authorization headers the mock received, so a test can
    assert the users service was (or was not) called.
    """
    import httpx

    received: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        authorization = request.headers.get("authorization", "")
        received.append(authorization)
        user = USERS_TOKENS.get(authorization.removeprefix("Bearer "))
        if user is None:
            return httpx.Response(401, json={"message": "Unauthorized"})
        return httpx.Response(200, json=user)

    original = app.state.user_service_client
    app.state.user_service_client = httpx.AsyncClient(
        base_url="http://users.test",
        transport=httpx.MockTransport(handler),
    )
    yield received
    app.state.user_service_client = original
