import json

import pytest
from starlette.websockets import WebSocketDisconnect

WS_URL = "/ws/stock"
ALLOWED_ORIGIN = "https://shop.example.com"


@pytest.fixture(autouse=True)
def ws_settings(app_env, monkeypatch):
    from app.core.config import settings

    monkeypatch.setattr(
        settings, "WS_ALLOWED_ORIGINS", f"http://localhost:3000, {ALLOWED_ORIGIN}"
    )
    monkeypatch.setattr(settings, "WS_AUTH_TIMEOUT_SECONDS", 0.3)
    return settings


def connect(client, **kwargs):
    return client.websocket_connect(WS_URL, **kwargs)


def expect_close(client, code, *, send=None, **kwargs):
    """Connect, optionally send a first frame, and return the close code."""
    with pytest.raises(WebSocketDisconnect) as closed:
        with connect(client, **kwargs) as ws:
            if send is not None:
                send(ws)
            ws.receive_json()
    assert closed.value.code == code


def test_valid_token_is_acknowledged(client, users_service):
    with connect(client) as ws:
        ws.send_json({"type": "auth", "token": "good-token"})

        assert ws.receive_json() == {"type": "auth.ok"}

    assert users_service == ["Bearer good-token"]


def test_allowed_origin_can_connect(client, users_service):
    with connect(client, headers={"origin": ALLOWED_ORIGIN}) as ws:
        ws.send_json({"type": "auth", "token": "good-token"})

        assert ws.receive_json() == {"type": "auth.ok"}


def test_unlisted_origin_is_refused_before_any_message(client, users_service):
    with pytest.raises(WebSocketDisconnect):
        with connect(client, headers={"origin": "https://evil.example.com"}):
            pass

    assert users_service == []


def test_any_origin_is_refused_when_none_is_allowed(
    client, users_service, ws_settings, monkeypatch
):
    monkeypatch.setattr(ws_settings, "WS_ALLOWED_ORIGINS", "")

    with pytest.raises(WebSocketDisconnect):
        with connect(client, headers={"origin": ALLOWED_ORIGIN}):
            pass


def test_invalid_token_closes_with_1008(client, users_service):
    expect_close(
        client,
        1008,
        send=lambda ws: ws.send_json({"type": "auth", "token": "bad-token"}),
    )


def test_users_service_failure_closes_with_1008(client, users_service, app):
    import httpx

    def boom(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("unreachable")

    app.state.user_service_client = httpx.AsyncClient(
        base_url="http://users.test", transport=httpx.MockTransport(boom)
    )

    expect_close(
        client,
        1008,
        send=lambda ws: ws.send_json({"type": "auth", "token": "good-token"}),
    )


@pytest.mark.parametrize(
    "frame",
    [
        "not json",
        "[]",
        '"auth"',
        json.dumps({"type": "hello", "token": "good-token"}),
        json.dumps({"type": "auth"}),
        json.dumps({"type": "auth", "token": 123}),
        json.dumps({"type": "auth", "token": ""}),
    ],
    ids=[
        "not-json",
        "json-array",
        "json-string",
        "wrong-type",
        "missing-token",
        "non-string-token",
        "empty-token",
    ],
)
def test_malformed_first_message_closes_with_1008(client, users_service, frame):
    expect_close(client, 1008, send=lambda ws: ws.send_text(frame))

    assert users_service == []


def test_binary_first_message_closes_with_1008(client, users_service):
    expect_close(client, 1008, send=lambda ws: ws.send_bytes(b"\x00\x01"))


def test_silence_closes_with_1008_after_the_timeout(client, users_service):
    expect_close(client, 1008)


def test_token_in_the_url_does_not_authenticate(client, users_service):
    with pytest.raises(WebSocketDisconnect) as closed:
        with client.websocket_connect(f"{WS_URL}?token=good-token") as ws:
            ws.receive_json()

    assert closed.value.code == 1008
    assert users_service == []
