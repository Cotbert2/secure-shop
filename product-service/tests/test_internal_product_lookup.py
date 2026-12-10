import uuid

import pytest

URL = "/internal/v1/products"


def lookup(client, headers, ids):
    return client.get(URL, params={"ids": ",".join(ids)}, headers=headers)


def test_requires_the_service_token(client, make_product):
    product = make_product()

    response = client.get(URL, params={"ids": product["id"]})

    assert response.status_code == 401


def test_returns_the_contract_shape(client, service_headers, make_product):
    product = make_product(stock=7, price="12.5", name="Mouse")

    response = lookup(client, service_headers, [product["id"]])

    assert response.status_code == 200
    assert response.json() == {
        "items": [
            {
                "productId": product["id"],
                "sku": product["sku"],
                "name": "Mouse",
                "unitPrice": "12.50",
                "stock": 7,
                "active": True,
            }
        ]
    }


def test_unit_price_is_always_a_two_decimal_string(
    client, service_headers, make_product
):
    whole = make_product(price="3")

    item = lookup(client, service_headers, [whole["id"]]).json()["items"][0]

    assert item["unitPrice"] == "3.00"


def test_unknown_ids_are_absent(client, service_headers, make_product):
    product = make_product()
    unknown = str(uuid.uuid4())

    response = lookup(client, service_headers, [product["id"], unknown])

    ids = [item["productId"] for item in response.json()["items"]]
    assert ids == [product["id"]]


def test_soft_deleted_product_is_reported_inactive(
    client, service_headers, make_product
):
    deleted = make_product(deleted=True, active=False)

    item = lookup(client, service_headers, [deleted["id"]]).json()["items"][0]

    assert item["productId"] == deleted["id"]
    assert item["active"] is False


def test_disabled_product_is_reported_inactive(client, service_headers, make_product):
    disabled = make_product(active=False)

    item = lookup(client, service_headers, [disabled["id"]]).json()["items"][0]

    assert item["active"] is False


def test_duplicated_ids_are_returned_once(client, service_headers, make_product):
    product = make_product()

    response = lookup(client, service_headers, [product["id"], product["id"]])

    assert len(response.json()["items"]) == 1


def test_one_hundred_ids_are_accepted(client, service_headers):
    ids = [str(uuid.uuid4()) for _ in range(100)]

    response = lookup(client, service_headers, ids)

    assert response.status_code == 200
    assert response.json() == {"items": []}


@pytest.mark.parametrize(
    "ids",
    [
        "",
        "not-a-uuid",
        f"{uuid.uuid4()},oops",
        ",".join(str(uuid.uuid4()) for _ in range(101)),
    ],
    ids=["empty", "malformed", "one-malformed", "too-many"],
)
def test_invalid_ids_are_rejected(client, service_headers, ids):
    response = client.get(URL, params={"ids": ids}, headers=service_headers)

    assert response.status_code == 422


def test_missing_ids_parameter_is_rejected(client, service_headers):
    response = client.get(URL, headers=service_headers)

    assert response.status_code == 422
