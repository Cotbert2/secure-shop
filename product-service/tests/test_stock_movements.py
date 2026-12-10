import uuid

import pytest
from sqlalchemy import text
from sqlalchemy.exc import IntegrityError

from tests.test_stock_reservation_create import body, reserve_url, stock_of


@pytest.fixture
def order_id() -> uuid.UUID:
    return uuid.uuid4()


@pytest.fixture
def put(client, service_headers, order_id):
    def _put(payload: dict):
        return client.put(reserve_url(order_id), json=payload, headers=service_headers)

    return _put


def movements(engine, product: dict) -> list[tuple[str, int, int]]:
    """(order_id, delta, stock_after) of a product in the order they happened."""
    with engine.connect() as connection:
        rows = connection.execute(
            text(
                "SELECT order_id::text, delta, stock_after FROM stock_movements "
                "WHERE product_id = :id ORDER BY id"
            ),
            {"id": product["id"]},
        ).all()
    return [(row[0], row[1], row[2]) for row in rows]


def test_reserving_records_a_negative_movement(engine, put, make_product, order_id):
    mouse = make_product(stock=10)

    put(body((mouse, 3)))

    assert movements(engine, mouse) == [(str(order_id), -3, 7)]


def test_adjusting_records_only_the_applied_delta(engine, put, make_product, order_id):
    mouse = make_product(stock=10)
    put(body((mouse, 3)))

    put(body((mouse, 5)))
    put(body((mouse, 4)))

    assert movements(engine, mouse) == [
        (str(order_id), -3, 7),
        (str(order_id), -2, 5),
        (str(order_id), 1, 6),
    ]


def test_releasing_records_a_positive_movement(engine, put, make_product, order_id):
    mouse = make_product(stock=10)
    put(body((mouse, 3)))

    put({"items": []})

    assert movements(engine, mouse) == [
        (str(order_id), -3, 7),
        (str(order_id), 3, 10),
    ]


def test_no_op_requests_record_nothing(engine, put, make_product, order_id):
    mouse = make_product(stock=10)
    put(body((mouse, 3)))

    put(body((mouse, 3)))
    put(body((mouse, 3)))

    assert movements(engine, mouse) == [(str(order_id), -3, 7)]


def test_products_without_a_delta_record_nothing(engine, put, make_product):
    changed = make_product(stock=10)
    unchanged = make_product(stock=10)
    put(body((changed, 1), (unchanged, 2)))

    put(body((changed, 2), (unchanged, 2)))

    assert len(movements(engine, changed)) == 2
    assert len(movements(engine, unchanged)) == 1


def test_rejected_requests_record_nothing(engine, put, make_product):
    plenty = make_product(stock=10)
    scarce = make_product(stock=1)
    ghost = {"id": str(uuid.uuid4())}

    insufficient = put(body((plenty, 2), (scarce, 5)))
    unavailable = put(body((plenty, 2), (ghost, 1)))

    assert insufficient.status_code == 409
    assert unavailable.status_code == 422
    assert movements(engine, plenty) == []
    assert movements(engine, scarce) == []
    assert stock_of(engine, plenty) == 10


def test_a_rolled_back_adjustment_keeps_the_previous_movements(
    engine, put, make_product, order_id
):
    mouse = make_product(stock=10)
    scarce = make_product(stock=1)
    put(body((mouse, 2), (scarce, 1)))

    response = put(body((mouse, 1), (scarce, 9)))

    assert response.status_code == 409
    assert movements(engine, mouse) == [(str(order_id), -2, 8)]


def test_database_rejects_a_zero_delta_movement(engine, make_product):
    mouse = make_product(stock=10)

    with pytest.raises(IntegrityError):
        with engine.begin() as connection:
            connection.execute(
                text(
                    "INSERT INTO stock_movements (product_id, order_id, delta, stock_after) "
                    "VALUES (:product_id, :order_id, 0, 10)"
                ),
                {"product_id": mouse["id"], "order_id": str(uuid.uuid4())},
            )


def test_database_rejects_a_negative_stock_after(engine, make_product):
    mouse = make_product(stock=10)

    with pytest.raises(IntegrityError):
        with engine.begin() as connection:
            connection.execute(
                text(
                    "INSERT INTO stock_movements (product_id, order_id, delta, stock_after) "
                    "VALUES (:product_id, :order_id, -1, -1)"
                ),
                {"product_id": mouse["id"], "order_id": str(uuid.uuid4())},
            )
