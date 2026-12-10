from uuid import UUID

from sqlalchemy import insert, select, update
from sqlalchemy.orm import Session

from app.models.product import Product
from app.models.stock_reservation import StockReservation


class StockError(Exception):
    def __init__(self, product_ids: list[UUID]) -> None:
        super().__init__(product_ids)
        self.product_ids = sorted(product_ids, key=str)


class ProductUnavailable(StockError):
    """A requested product does not exist or is not active."""


class InsufficientStock(StockError):
    """At least one product cannot cover the requested quantity."""


def _is_active(product: Product) -> bool:
    return product.estado and product.fecha_eliminacion is None


def set_reservation(
    db: Session,
    order_id: UUID,
    quantities: dict[UUID, int],
) -> list[tuple[Product, int, int]]:
    """Reserve stock for an order in a single transaction.

    Returns (product, reserved quantity, remaining stock) in request order.
    Raises ProductUnavailable or InsufficientStock after rolling back, so
    either every product is updated or none is.
    """
    with db.begin():
        # Lock the rows in a stable order so two concurrent reservations that
        # share products can never deadlock each other.
        products = {
            product.id: product
            for product in db.scalars(
                select(Product)
                .where(Product.id.in_(list(quantities)))
                .order_by(Product.id)
                .with_for_update()
            )
        }

        unavailable = [
            product_id
            for product_id in quantities
            if product_id not in products or not _is_active(products[product_id])
        ]
        if unavailable:
            raise ProductUnavailable(unavailable)

        remaining: dict[UUID, int] = {}
        insufficient: list[UUID] = []

        for product_id in sorted(quantities, key=str):
            delta = quantities[product_id]
            new_stock = db.execute(
                update(Product)
                .where(Product.id == product_id, Product.stock >= delta)
                .values(stock=Product.stock - delta)
                .returning(Product.stock)
                .execution_options(synchronize_session=False)
            ).scalar_one_or_none()

            if new_stock is None:
                insufficient.append(product_id)
            else:
                remaining[product_id] = new_stock

        if insufficient:
            raise InsufficientStock(insufficient)

        if quantities:
            db.execute(
                insert(StockReservation),
                [
                    {
                        "order_id": order_id,
                        "product_id": product_id,
                        "quantity": quantity,
                    }
                    for product_id, quantity in quantities.items()
                ],
            )

    return [
        (products[product_id], quantity, remaining[product_id])
        for product_id, quantity in quantities.items()
    ]
