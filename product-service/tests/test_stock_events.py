import contextlib
import json
import re
import uuid

import anyio
import pytest
from starlette.websockets import WebSocketDisconnect

from tests.test_stock_reservation_create import body, reserve_url, stock_of

WS_URL = "/ws/stock"
ISO_UTC = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?Z$")


@pytest.fixture(autouse=True)
def ws_settings(app_env, monkeypatch):
    from app.core.config import settings

    monkeypatch.setattr(settings, "WS_ALLOWED_ORIGINS", "")
    monkeypatch.setattr(settings, "WS_AUTH_TIMEOUT_SECONDS", 5.0)


@pytest.fixture
def order_id() -> uuid.UUID:
    return uuid.uuid4()


@pytest.fixture
def put(client, service_headers, order_id):
    def _put(payload: dict, order=None):
        return client.put(
            reserve_url(order or order_id), json=payload, headers=service_headers
        )

    return _put


@pytest.fixture
def open_socket(client, users_service):
    with contextlib.ExitStack() as stack:

        def _open(*, authenticate: bool = True):
            ws = stack.enter_context(client.websocket_connect(WS_URL))
            if authenticate:
                ws.send_json({"type": "auth", "token": "good-token"})
                assert receive(ws) == {"type": "auth.ok"}
            return ws

        yield _open


def receive(ws, timeout: float = 3.0) -> dict:
    # The websocket test session blocks forever on an empty queue, so wait with
    # a deadline to turn a missing event into a test failure instead of a hang.
    async def _receive():
        with anyio.fail_after(timeout):
            return await ws._send_rx.receive()

    message = ws.portal.call(_receive)
    ws._raise_on_close(message)
    return json.loads(message["text"])


def assert_no_event(ws) -> None:
    with pytest.raises(TimeoutError):
        receive(ws, timeout=0.3)


def test_authenticated_socket_receives_one_event_per_changed_product(
    put, open_socket, make_product
):
    mouse = make_product(stock=10)
    keyboard = make_product(stock=4)
    ws = open_socket()

    put(body((mouse, 3), (keyboard, 4)))

    events = [receive(ws), receive(ws)]
    by_product = {event["productId"]: event for event in events}
    assert set(by_product) == {mouse["id"], keyboard["id"]}
    assert by_product[mouse["id"]]["stock"] == 7
    assert by_product[keyboard["id"]]["stock"] == 0
    assert_no_event(ws)


def test_event_has_the_contract_shape(put, open_socket, make_product):
    mouse = make_product(stock=10)
    ws = open_socket()

    put(body((mouse, 3)))

    event = receive(ws)
    assert set(event) == {"type", "productId", "sku", "stock", "at"}
    assert event["type"] == "stock.updated"
    assert event["productId"] == mouse["id"]
    assert event["sku"] == mouse["sku"]
    assert event["stock"] == 7
    assert ISO_UTC.match(event["at"])


def test_releases_are_published_too(put, open_socket, make_product):
    mouse = make_product(stock=10)
    put(body((mouse, 3)))
    ws = open_socket()

    put({"items": []})

    event = receive(ws)
    assert event["productId"] == mouse["id"]
    assert event["stock"] == 10


def test_every_authenticated_socket_receives_the_event(
    put, open_socket, make_product
):
    mouse = make_product(stock=10)
    first, second = open_socket(), open_socket()

    put(body((mouse, 1)))

    assert receive(first)["productId"] == mouse["id"]
    assert receive(second)["productId"] == mouse["id"]


def test_unauthenticated_socket_never_receives_events(
    put, open_socket, make_product
):
    mouse = make_product(stock=10)
    anonymous = open_socket(authenticate=False)
    authenticated = open_socket()

    put(body((mouse, 1)))

    assert receive(authenticated)["productId"] == mouse["id"]
    assert_no_event(anonymous)


def test_socket_with_a_rejected_token_never_receives_events(
    client, put, open_socket, make_product
):
    mouse = make_product(stock=10)
    authenticated = open_socket()

    with pytest.raises(WebSocketDisconnect):
        with client.websocket_connect(WS_URL) as rejected:
            rejected.send_json({"type": "auth", "token": "bad-token"})
            put(body((mouse, 1)))
            receive(rejected)

    assert receive(authenticated)["productId"] == mouse["id"]


def test_no_op_and_rejected_requests_publish_nothing(
    put, open_socket, make_product
):
    mouse = make_product(stock=10)
    scarce = make_product(stock=0)
    sentinel = make_product(stock=10)
    put(body((mouse, 2)))
    ws = open_socket()

    put(body((mouse, 2)))
    assert put(body((mouse, 2), (scarce, 1))).status_code == 409
    assert put(body((mouse, 2), ({"id": str(uuid.uuid4())}, 1))).status_code == 422
    assert_no_event(ws)

    put(body((sentinel, 1)), order=uuid.uuid4())
    assert receive(ws)["productId"] == sentinel["id"]


def test_events_are_published_after_the_transaction_commits(
    engine, put, open_socket, make_product, monkeypatch
):
    from app.services.stock_events import stock_events

    mouse = make_product(stock=10)
    ws = open_socket()
    stock_seen_at_publish: list[int] = []
    original = stock_events.broadcast

    async def spy(events):
        stock_seen_at_publish.append(stock_of(engine, mouse))
        await original(events)

    monkeypatch.setattr(stock_events, "broadcast", spy)

    put(body((mouse, 4)))

    assert receive(ws)["stock"] == 6
    assert stock_seen_at_publish == [6]


def test_closed_sockets_are_forgotten_and_do_not_break_reservations(
    put, open_socket, make_product, client, users_service
):
    from app.services.stock_events import stock_events

    mouse = make_product(stock=10)
    before = stock_events.connection_count

    with client.websocket_connect(WS_URL) as ws:
        ws.send_json({"type": "auth", "token": "good-token"})
        assert receive(ws) == {"type": "auth.ok"}
        assert stock_events.connection_count == before + 1

    response = put(body((mouse, 1)))

    assert response.status_code == 200
    assert stock_events.connection_count == before
