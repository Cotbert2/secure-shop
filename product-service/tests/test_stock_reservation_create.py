import threading
import uuid

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import text
from sqlalchemy.exc import IntegrityError


def reserve_url(order_id) -> str:
    return f"/internal/v1/stock/reservations/{order_id}"


def body(*pairs: tuple[dict, int]) -> dict:
    return {
        "items": [{"productId": p["id"], "quantity": q} for p, q in pairs],
    }


def stock_of(engine, product: dict) -> int:
    with engine.connect() as connection:
        return connection.execute(
            text("SELECT stock FROM products WHERE id = :id"),
            {"id": product["id"]},
        ).scalar_one()


def reservation_rows(engine, order_id) -> list[tuple[str, int]]:
    with engine.connect() as connection:
        rows = connection.execute(
            text(
                "SELECT product_id::text, quantity FROM stock_reservations "
                "WHERE order_id = :order_id ORDER BY product_id"
            ),
            {"order_id": str(order_id)},
        ).all()
    return [(row[0], row[1]) for row in rows]


@pytest.fixture
def order_id() -> uuid.UUID:
    return uuid.uuid4()


def test_requires_the_service_token(client, order_id):
    response = client.put(reserve_url(order_id), json={"items": []})

    assert response.status_code == 401


def test_reserves_stock_and_returns_the_contract_body(
    client, engine, service_headers, make_product, order_id
):
    mouse = make_product(stock=10, price="12.50", name="Mouse")
    keyboard = make_product(stock=5, price="40", name="Keyboard")

    response = client.put(
        reserve_url(order_id),
        json=body((mouse, 2), (keyboard, 5)),
        headers=service_headers,
    )

    assert response.status_code == 200
    assert response.json() == {
        "orderId": str(order_id),
        "items": [
            {
                "productId": mouse["id"],
                "sku": mouse["sku"],
                "name": "Mouse",
                "unitPrice": "12.50",
                "quantity": 2,
                "stock": 8,
            },
            {
                "productId": keyboard["id"],
                "sku": keyboard["sku"],
                "name": "Keyboard",
                "unitPrice": "40.00",
                "quantity": 5,
                "stock": 0,
            },
        ],
    }
    assert stock_of(engine, mouse) == 8
    assert stock_of(engine, keyboard) == 0
    assert reservation_rows(engine, order_id) == sorted(
        [(mouse["id"], 2), (keyboard["id"], 5)]
    )


def test_insufficient_stock_leaves_every_product_untouched(
    client, engine, service_headers, make_product, order_id
):
    plenty = make_product(stock=10)
    scarce = make_product(stock=1)
    scarcer = make_product(stock=0)

    response = client.put(
        reserve_url(order_id),
        json=body((plenty, 3), (scarce, 2), (scarcer, 1)),
        headers=service_headers,
    )

    assert response.status_code == 409
    assert response.json() == {
        "code": "INSUFFICIENT_STOCK",
        "productIds": sorted([scarce["id"], scarcer["id"]]),
    }
    assert stock_of(engine, plenty) == 10
    assert stock_of(engine, scarce) == 1
    assert stock_of(engine, scarcer) == 0
    assert reservation_rows(engine, order_id) == []


def test_unknown_product_is_unavailable_and_nothing_is_applied(
    client, engine, service_headers, make_product, order_id
):
    real = make_product(stock=10)
    ghost = {"id": str(uuid.uuid4())}

    response = client.put(
        reserve_url(order_id),
        json=body((real, 1), (ghost, 1)),
        headers=service_headers,
    )

    assert response.status_code == 422
    assert response.json() == {
        "code": "PRODUCT_UNAVAILABLE",
        "productIds": [ghost["id"]],
    }
    assert stock_of(engine, real) == 10
    assert reservation_rows(engine, order_id) == []


@pytest.mark.parametrize(
    "flags",
    [{"active": False}, {"deleted": True, "active": False}, {"deleted": True}],
    ids=["disabled", "soft-deleted", "deleted-but-flagged-active"],
)
def test_inactive_product_is_unavailable_and_nothing_is_applied(
    client, engine, service_headers, make_product, order_id, flags
):
    real = make_product(stock=10)
    inactive = make_product(stock=10, **flags)

    response = client.put(
        reserve_url(order_id),
        json=body((real, 1), (inactive, 1)),
        headers=service_headers,
    )

    assert response.status_code == 422
    assert response.json() == {
        "code": "PRODUCT_UNAVAILABLE",
        "productIds": [inactive["id"]],
    }
    assert stock_of(engine, real) == 10
    assert stock_of(engine, inactive) == 10
    assert reservation_rows(engine, order_id) == []


def test_unavailable_takes_precedence_over_insufficient(
    client, service_headers, make_product, order_id
):
    scarce = make_product(stock=0)
    ghost = {"id": str(uuid.uuid4())}

    response = client.put(
        reserve_url(order_id),
        json=body((scarce, 1), (ghost, 1)),
        headers=service_headers,
    )

    assert response.status_code == 422
    assert response.json()["code"] == "PRODUCT_UNAVAILABLE"


def test_empty_reservation_is_accepted(client, service_headers, order_id):
    response = client.put(
        reserve_url(order_id), json={"items": []}, headers=service_headers
    )

    assert response.status_code == 200
    assert response.json() == {"orderId": str(order_id), "items": []}


def product_payload(product_id, quantity=1) -> dict:
    return {"productId": str(product_id), "quantity": quantity}


@pytest.mark.parametrize(
    "payload",
    [
        {},
        {"items": None},
        {"items": [product_payload(uuid.uuid4(), 0)]},
        {"items": [product_payload(uuid.uuid4(), 101)]},
        {"items": [product_payload(uuid.uuid4(), -1)]},
        {"items": [{"productId": "nope", "quantity": 1}]},
        {"items": [product_payload(uuid.uuid4()) for _ in range(101)]},
        {"items": [product_payload(uuid.UUID(int=1)), product_payload(uuid.UUID(int=1))]},
    ],
    ids=[
        "missing-items",
        "null-items",
        "quantity-zero",
        "quantity-over-100",
        "quantity-negative",
        "bad-uuid",
        "over-100-items",
        "duplicated-product",
    ],
)
def test_invalid_body_is_rejected_with_422(
    client, service_headers, order_id, payload
):
    response = client.put(
        reserve_url(order_id), json=payload, headers=service_headers
    )

    assert response.status_code == 422


def test_one_hundred_items_are_accepted(client, service_headers, make_product, order_id):
    products = [make_product(stock=1) for _ in range(100)]

    response = client.put(
        reserve_url(order_id),
        json=body(*[(p, 1) for p in products]),
        headers=service_headers,
    )

    assert response.status_code == 200
    assert len(response.json()["items"]) == 100


def test_two_reservations_race_for_the_last_unit_and_exactly_one_wins(
    app, engine, service_headers, make_product
):
    rounds = 5

    for _ in range(rounds):
        last_unit = make_product(stock=1)
        barrier = threading.Barrier(2)
        statuses: list[int] = []
        lock = threading.Lock()

        def reserve() -> None:
            # One client (and therefore one database session) per thread.
            thread_client = TestClient(app)
            payload = body((last_unit, 1))
            url = reserve_url(uuid.uuid4())
            barrier.wait()
            response = thread_client.put(url, json=payload, headers=service_headers)
            with lock:
                statuses.append(response.status_code)

        threads = [threading.Thread(target=reserve) for _ in range(2)]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join(timeout=30)

        assert sorted(statuses) == [200, 409]
        assert stock_of(engine, last_unit) == 0


def test_database_rejects_negative_stock(engine, make_product):
    product = make_product(stock=3)

    with pytest.raises(IntegrityError):
        with engine.begin() as connection:
            connection.execute(
                text("UPDATE products SET stock = -1 WHERE id = :id"),
                {"id": product["id"]},
            )

    assert stock_of(engine, product) == 3


def test_database_rejects_a_reservation_with_quantity_zero(engine, make_product):
    product = make_product()

    with pytest.raises(IntegrityError):
        with engine.begin() as connection:
            connection.execute(
                text(
                    "INSERT INTO stock_reservations (order_id, product_id, quantity) "
                    "VALUES (:order_id, :product_id, 0)"
                ),
                {"order_id": str(uuid.uuid4()), "product_id": product["id"]},
            )


def test_database_rejects_a_reservation_for_an_unknown_product(engine):
    with pytest.raises(IntegrityError):
        with engine.begin() as connection:
            connection.execute(
                text(
                    "INSERT INTO stock_reservations (order_id, product_id, quantity) "
                    "VALUES (:order_id, :product_id, 1)"
                ),
                {"order_id": str(uuid.uuid4()), "product_id": str(uuid.uuid4())},
            )


def test_database_rejects_a_duplicated_reservation_row(engine, make_product):
    product = make_product()
    params = {"order_id": str(uuid.uuid4()), "product_id": product["id"]}
    insert = text(
        "INSERT INTO stock_reservations (order_id, product_id, quantity) "
        "VALUES (:order_id, :product_id, 1)"
    )

    with engine.begin() as connection:
        connection.execute(insert, params)

    with pytest.raises(IntegrityError):
        with engine.begin() as connection:
            connection.execute(insert, params)

    with engine.begin() as connection:
        connection.execute(
            text("DELETE FROM stock_reservations WHERE order_id = :order_id"),
            params,
        )
