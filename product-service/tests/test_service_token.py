import pytest
from fastapi.testclient import TestClient

TOKEN = "t" * 40
GENERIC_BODY = {"detail": "Unauthorized"}


@pytest.fixture
def settings(app_env):
    from app.core.config import settings

    return settings


@pytest.fixture
def guarded_client(app_env) -> TestClient:
    # Isolated app: the dependency is exercised without adding any endpoint
    # to the production routers.
    from fastapi import APIRouter, Depends, FastAPI

    from app.security.service_token import require_service_token

    router = APIRouter(dependencies=[Depends(require_service_token)])

    @router.get("/probe")
    def probe() -> dict[str, bool]:
        return {"ok": True}

    test_app = FastAPI()
    test_app.include_router(router)
    return TestClient(test_app)


@pytest.fixture
def configured_token(settings, monkeypatch: pytest.MonkeyPatch) -> str:
    monkeypatch.setattr(settings, "PRODUCTS_SERVICE_TOKEN", TOKEN)
    return TOKEN


def test_valid_token_is_accepted(guarded_client, configured_token):
    response = guarded_client.get("/probe", headers={"X-Service-Token": TOKEN})

    assert response.status_code == 200
    assert response.json() == {"ok": True}


def test_missing_header_is_rejected(guarded_client, configured_token):
    response = guarded_client.get("/probe")

    assert response.status_code == 401
    assert response.json() == GENERIC_BODY


def test_wrong_token_is_rejected_with_the_same_generic_body(
    guarded_client, configured_token
):
    response = guarded_client.get("/probe", headers={"X-Service-Token": "x" * 40})

    assert response.status_code == 401
    assert response.json() == GENERIC_BODY


@pytest.mark.parametrize("configured", [None, ""])
def test_unconfigured_token_rejects_every_request(
    guarded_client, settings, monkeypatch, configured
):
    monkeypatch.setattr(settings, "PRODUCTS_SERVICE_TOKEN", configured)

    for headers in ({}, {"X-Service-Token": ""}, {"X-Service-Token": "anything"}):
        response = guarded_client.get("/probe", headers=headers)

        assert response.status_code == 401
        assert response.json() == GENERIC_BODY


def test_internal_router_is_prefixed_and_guarded(app_env):
    from app.api.internal.router import internal_router
    from app.security.service_token import require_service_token

    assert internal_router.prefix == "/internal/v1"
    assert any(
        dep.dependency is require_service_token
        for dep in internal_router.dependencies
    )
