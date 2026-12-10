from dataclasses import dataclass
from uuid import UUID

from sqlalchemy import delete, func, insert, select, update
from sqlalchemy.orm import Session

from app.models.product import Product
from app.models.stock_movement import StockMovement
from app.models.stock_reservation import StockReservation
from app.services.stock_events import StockChange


class StockError(Exception):
    def __init__(self, product_ids: list[UUID]) -> None:
        super().__init__(product_ids)
        self.product_ids = sorted(product_ids, key=str)


class ProductUnavailable(StockError):
    """A product needs more stock but does not exist or is not active."""


class InsufficientStock(StockError):
    """At least one product cannot cover the requested increase."""


@dataclass(frozen=True)
class ReservationResult:
    # (product, reserved quantity, remaining stock) in request order.
    items: list[tuple[Product, int, int]]
    # One entry per applied delta; empty for a no-op request.
    changes: list[StockChange]


def _is_active(product: Product) -> bool:
    return product.estado and product.fecha_eliminacion is None


def set_reservation(
    db: Session,
    order_id: UUID,
    quantities: dict[UUID, int],
) -> ReservationResult:
    """Set the reservation of an order to exactly `quantities`.

    Only the per-product delta against the stored reservation is applied, all
    in a single transaction. The caller publishes the returned changes only
    after this function returns, that is, after the commit. Raises ProductUnavailable or InsufficientStock
    after rolling back, so either every delta is applied or none is.
    """
    with db.begin():
        # Serialize concurrent requests for the same order: without a stored
        # row there is nothing to lock yet, and two first-time requests would
        # otherwise both try to insert the same reservation.
        db.execute(
            select(func.pg_advisory_xact_lock(func.hashtextextended(str(order_id), 0)))
        )

        existing: dict[UUID, int] = dict(
            db.execute(
                select(StockReservation.product_id, StockReservation.quantity).where(
                    StockReservation.order_id == order_id
                )
            ).all()
        )

        deltas = {
            product_id: quantities.get(product_id, 0) - existing.get(product_id, 0)
            for product_id in quantities.keys() | existing.keys()
        }
        deltas = {product_id: delta for product_id, delta in deltas.items() if delta}

        # Lock the rows in a stable order so two concurrent reservations that
        # share products can never deadlock each other.
        products = {
            product.id: product
            for product in db.scalars(
                select(Product)
                .where(Product.id.in_(list(quantities.keys() | existing.keys())))
                .order_by(Product.id)
                .with_for_update()
            )
        }

        # Releases are always accepted; only increases need an active product.
        unavailable = [
            product_id
            for product_id, delta in deltas.items()
            if delta > 0
            and (product_id not in products or not _is_active(products[product_id]))
        ]
        if unavailable:
            raise ProductUnavailable(unavailable)

        remaining: dict[UUID, int] = {
            product_id: product.stock for product_id, product in products.items()
        }
        insufficient: list[UUID] = []
        changes: list[StockChange] = []

        for product_id in sorted(deltas, key=str):
            delta = deltas[product_id]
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
                changes.append(
                    StockChange(
                        product_id=product_id,
                        sku=products[product_id].sku,
                        stock=new_stock,
                    )
                )
                db.execute(
                    insert(StockMovement).values(
                        product_id=product_id,
                        order_id=order_id,
                        delta=-delta,
                        stock_after=new_stock,
                    )
                )

        if insufficient:
            raise InsufficientStock(insufficient)

        _persist_reservation(db, order_id, quantities, existing)

    return ReservationResult(
        items=[
            (products[product_id], quantity, remaining[product_id])
            for product_id, quantity in quantities.items()
        ],
        changes=changes,
    )


def _persist_reservation(
    db: Session,
    order_id: UUID,
    quantities: dict[UUID, int],
    existing: dict[UUID, int],
) -> None:
    removed = [product_id for product_id in existing if product_id not in quantities]
    if removed:
        db.execute(
            delete(StockReservation).where(
                StockReservation.order_id == order_id,
                StockReservation.product_id.in_(removed),
            )
        )

    for product_id, quantity in quantities.items():
        if product_id not in existing:
            db.execute(
                insert(StockReservation).values(
                    order_id=order_id, product_id=product_id, quantity=quantity
                )
            )
        elif existing[product_id] != quantity:
            db.execute(
                update(StockReservation)
                .where(
                    StockReservation.order_id == order_id,
                    StockReservation.product_id == product_id,
                )
                .values(quantity=quantity)
            )
