import threading
import uuid

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import text

from tests.test_stock_reservation_create import (
    body,
    reservation_rows,
    reserve_url,
    stock_of,
)


@pytest.fixture
def order_id() -> uuid.UUID:
    return uuid.uuid4()


@pytest.fixture
def put(client, service_headers, order_id):
    def _put(payload: dict):
        return client.put(reserve_url(order_id), json=payload, headers=service_headers)

    return _put


def deactivate(engine, product: dict) -> None:
    with engine.begin() as connection:
        connection.execute(
            text("UPDATE products SET estado = false WHERE id = :id"),
            {"id": product["id"]},
        )


def test_increase_takes_only_the_difference(engine, put, make_product, order_id):
    mouse = make_product(stock=10)
    assert put(body((mouse, 2))).status_code == 200

    response = put(body((mouse, 5)))

    assert response.status_code == 200
    assert response.json()["items"][0]["quantity"] == 5
    assert response.json()["items"][0]["stock"] == 5
    assert stock_of(engine, mouse) == 5
    assert reservation_rows(engine, order_id) == [(mouse["id"], 5)]


def test_decrease_returns_the_difference(engine, put, make_product, order_id):
    mouse = make_product(stock=10)
    put(body((mouse, 5)))

    response = put(body((mouse, 2)))

    assert response.status_code == 200
    assert response.json()["items"][0]["stock"] == 8
    assert stock_of(engine, mouse) == 8
    assert reservation_rows(engine, order_id) == [(mouse["id"], 2)]


def test_mixed_adjustment_adds_changes_and_removes_products(
    engine, put, make_product, order_id
):
    kept = make_product(stock=10)
    dropped = make_product(stock=10)
    added = make_product(stock=10)
    put(body((kept, 2), (dropped, 3)))

    response = put(body((kept, 4), (added, 1)))

    assert response.status_code == 200
    assert stock_of(engine, kept) == 6
    assert stock_of(engine, dropped) == 10
    assert stock_of(engine, added) == 9
    assert reservation_rows(engine, order_id) == sorted(
        [(kept["id"], 4), (added["id"], 1)]
    )


def test_empty_list_releases_everything_and_removes_the_rows(
    engine, put, make_product, order_id
):
    mouse = make_product(stock=10)
    keyboard = make_product(stock=4)
    put(body((mouse, 3), (keyboard, 4)))

    response = put({"items": []})

    assert response.status_code == 200
    assert response.json() == {"orderId": str(order_id), "items": []}
    assert stock_of(engine, mouse) == 10
    assert stock_of(engine, keyboard) == 4
    assert reservation_rows(engine, order_id) == []


def test_repeating_the_same_body_is_a_no_op(engine, put, make_product, order_id):
    mouse = make_product(stock=10)
    payload = body((mouse, 3))

    first = put(payload)
    second = put(payload)
    third = put(payload)

    assert first.status_code == second.status_code == third.status_code == 200
    assert second.json() == first.json()
    assert third.json() == first.json()
    assert stock_of(engine, mouse) == 7
    assert reservation_rows(engine, order_id) == [(mouse["id"], 3)]


def test_releasing_everything_twice_is_a_no_op(engine, put, make_product):
    mouse = make_product(stock=10)
    put(body((mouse, 3)))

    put({"items": []})
    response = put({"items": []})

    assert response.status_code == 200
    assert stock_of(engine, mouse) == 10


def test_release_is_accepted_for_an_inactive_product(
    engine, put, make_product, order_id
):
    mouse = make_product(stock=10)
    put(body((mouse, 4)))
    deactivate(engine, mouse)

    response = put({"items": []})

    assert response.status_code == 200
    assert stock_of(engine, mouse) == 10
    assert reservation_rows(engine, order_id) == []


def test_decrease_and_unchanged_quantities_are_accepted_for_inactive_products(
    engine, put, make_product, order_id
):
    shrinking = make_product(stock=10)
    unchanged = make_product(stock=10)
    put(body((shrinking, 4), (unchanged, 2)))
    deactivate(engine, shrinking)
    deactivate(engine, unchanged)

    response = put(body((shrinking, 1), (unchanged, 2)))

    assert response.status_code == 200
    assert stock_of(engine, shrinking) == 9
    assert stock_of(engine, unchanged) == 8


def test_increase_is_rejected_for_an_inactive_product(
    engine, put, make_product, order_id
):
    active = make_product(stock=10)
    inactive = make_product(stock=10)
    put(body((active, 2), (inactive, 2)))
    deactivate(engine, inactive)

    response = put(body((active, 1), (inactive, 5)))

    assert response.status_code == 422
    assert response.json() == {
        "code": "PRODUCT_UNAVAILABLE",
        "productIds": [inactive["id"]],
    }
    assert stock_of(engine, active) == 8
    assert stock_of(engine, inactive) == 8
    assert reservation_rows(engine, order_id) == sorted(
        [(active["id"], 2), (inactive["id"], 2)]
    )


def test_insufficient_increase_rolls_back_the_releases_in_the_same_request(
    engine, put, make_product, order_id
):
    released = make_product(stock=10)
    scarce = make_product(stock=3)
    put(body((released, 4), (scarce, 1)))

    response = put(body((released, 1), (scarce, 9)))

    assert response.status_code == 409
    assert response.json() == {
        "code": "INSUFFICIENT_STOCK",
        "productIds": [scarce["id"]],
    }
    assert stock_of(engine, released) == 6
    assert stock_of(engine, scarce) == 2
    assert reservation_rows(engine, order_id) == sorted(
        [(released["id"], 4), (scarce["id"], 1)]
    )


def test_reservations_of_different_orders_are_independent(
    engine, client, service_headers, make_product
):
    mouse = make_product(stock=10)
    first, second = uuid.uuid4(), uuid.uuid4()

    client.put(reserve_url(first), json=body((mouse, 3)), headers=service_headers)
    client.put(reserve_url(second), json=body((mouse, 2)), headers=service_headers)
    client.put(reserve_url(first), json={"items": []}, headers=service_headers)

    assert stock_of(engine, mouse) == 8
    assert reservation_rows(engine, first) == []
    assert reservation_rows(engine, second) == [(mouse["id"], 2)]


def test_concurrent_identical_requests_for_a_new_order_apply_the_delta_once(
    app, engine, service_headers, make_product, order_id
):
    mouse = make_product(stock=10)
    barrier = threading.Barrier(2)
    statuses: list[int] = []
    lock = threading.Lock()

    def reserve() -> None:
        thread_client = TestClient(app)
        barrier.wait()
        response = thread_client.put(
            reserve_url(order_id), json=body((mouse, 3)), headers=service_headers
        )
        with lock:
            statuses.append(response.status_code)

    threads = [threading.Thread(target=reserve) for _ in range(2)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(timeout=30)

    assert statuses == [200, 200]
    assert stock_of(engine, mouse) == 7
    assert reservation_rows(engine, order_id) == [(mouse["id"], 3)]
