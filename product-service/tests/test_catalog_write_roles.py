import uuid

import pytest
from sqlalchemy import text


@pytest.fixture
def cleanup(engine):
    """Remove catalog rows created through the API by SKU / category code."""
    skus: list[str] = []
    codes: list[str] = []

    yield skus, codes

    with engine.begin() as connection:
        connection.execute(
            text(
                "DELETE FROM product_categories WHERE product_id IN "
                "(SELECT id FROM products WHERE sku = ANY(:skus)) "
                "OR category_id IN (SELECT id FROM categories WHERE codigo = ANY(:codes))"
            ),
            {"skus": skus, "codes": codes},
        )
        connection.execute(
            text("DELETE FROM products WHERE sku = ANY(:skus)"), {"skus": skus}
        )
        connection.execute(
            text("DELETE FROM categories WHERE codigo = ANY(:codes)"), {"codes": codes}
        )


@pytest.fixture
def catalog(client, act_as, make_product, cleanup):
    """An existing product and category, created as ADMIN."""
    skus, codes = cleanup
    product = make_product()
    skus.append(product["sku"])

    code = f"CAT-{uuid.uuid4().hex[:8]}"
    codes.append(code)
    act_as("ADMIN")
    category = client.post(
        "/api/v1/categories/", json={"codigo": code, "nombre": "Peripherals"}
    )
    assert category.status_code == 201
    return {"product": product, "category_id": category.json()["id"]}


def new_product_payload() -> dict:
    return {
        "sku": f"SKU-{uuid.uuid4().hex[:10]}",
        "nombre": "Keyboard",
        "precio_venta": "20.00",
        "stock": 5,
        "stock_minimo": 1,
    }


def new_category_payload() -> dict:
    return {"codigo": f"CAT-{uuid.uuid4().hex[:8]}", "nombre": "Cables"}


def test_operator_cannot_create_a_product(client, act_as):
    act_as("OPERADOR")

    response = client.post("/api/v1/products/", json=new_product_payload())

    assert response.status_code == 403


def test_operator_cannot_update_a_product(client, act_as, catalog):
    act_as("OPERADOR")

    response = client.patch(
        f"/api/v1/products/{catalog['product']['id']}", json={"nombre": "Renamed"}
    )

    assert response.status_code == 403


def test_operator_cannot_create_a_category(client, act_as):
    act_as("OPERADOR")

    response = client.post("/api/v1/categories/", json=new_category_payload())

    assert response.status_code == 403


def test_operator_cannot_manage_product_categories(client, act_as, catalog):
    act_as("OPERADOR")

    created = client.post(
        "/api/v1/product-categories/",
        json={
            "product_id": catalog["product"]["id"],
            "category_id": catalog["category_id"],
        },
    )
    updated = client.patch(
        f"/api/v1/product-categories/{uuid.uuid4()}", json={"estado": False}
    )
    deleted = client.delete(f"/api/v1/product-categories/{uuid.uuid4()}")

    assert created.status_code == 403
    assert updated.status_code == 403
    assert deleted.status_code == 403


def test_admin_can_create_and_update_a_product(client, act_as, cleanup):
    skus, _ = cleanup
    act_as("ADMIN")
    payload = new_product_payload()
    skus.append(payload["sku"])

    created = client.post("/api/v1/products/", json=payload)
    updated = client.patch(
        f"/api/v1/products/{created.json()['id']}", json={"nombre": "Renamed"}
    )

    assert created.status_code == 201
    assert updated.status_code == 200
    assert updated.json()["nombre"] == "Renamed"


def test_admin_can_create_a_category(client, act_as, cleanup):
    _, codes = cleanup
    act_as("ADMIN")
    payload = new_category_payload()
    codes.append(payload["codigo"])

    response = client.post("/api/v1/categories/", json=payload)

    assert response.status_code == 201


def test_admin_can_manage_product_categories(client, act_as, catalog):
    act_as("ADMIN")

    created = client.post(
        "/api/v1/product-categories/",
        json={
            "product_id": catalog["product"]["id"],
            "category_id": catalog["category_id"],
        },
    )
    updated = client.patch(
        f"/api/v1/product-categories/{created.json()['id']}", json={"estado": False}
    )

    assert created.status_code == 201
    assert updated.status_code == 200


@pytest.mark.parametrize("role", ["CLIENTE", "OPERADOR"])
def test_clients_and_operators_can_still_read_products(
    client, act_as, make_product, role
):
    product = make_product()
    act_as(role)

    listing = client.get("/api/v1/products/")
    single = client.get(f"/api/v1/products/{product['id']}")

    assert listing.status_code == 200
    assert single.status_code == 200
    assert single.json()["sku"] == product["sku"]


@pytest.mark.parametrize("role", ["CLIENTE", "OPERADOR"])
def test_clients_and_operators_can_still_read_categories(client, act_as, role):
    act_as(role)

    assert client.get("/api/v1/categories/").status_code == 200
