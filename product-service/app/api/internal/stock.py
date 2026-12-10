from uuid import UUID

from fastapi import APIRouter, Depends, status
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import JSONResponse
from sqlalchemy.orm import Session

from app.api.deps import get_db
from app.schemas.internal import (
    ReservationIn,
    ReservationItemOut,
    ReservationOut,
    StockFailure,
)
from app.services.stock_events import stock_events
from app.services.stock import InsufficientStock, ProductUnavailable, set_reservation

router = APIRouter(tags=["Internal"])


def _failure(status_code: int, code: str, error) -> JSONResponse:
    body = StockFailure(code=code, productIds=error.product_ids)
    return JSONResponse(status_code=status_code, content=body.model_dump(mode="json"))


@router.put(
    "/stock/reservations/{order_id}",
    response_model=ReservationOut,
    responses={
        409: {"model": StockFailure},
        422: {"model": StockFailure},
    },
)
async def put_reservation(
    order_id: UUID,
    payload: ReservationIn,
    db: Session = Depends(get_db),
):
    quantities = {item.productId: item.quantity for item in payload.items}

    try:
        result = await run_in_threadpool(set_reservation, db, order_id, quantities)
    except ProductUnavailable as error:
        return _failure(
            status.HTTP_422_UNPROCESSABLE_CONTENT, "PRODUCT_UNAVAILABLE", error
        )
    except InsufficientStock as error:
        return _failure(status.HTTP_409_CONFLICT, "INSUFFICIENT_STOCK", error)

    # The transaction has committed; only now are the changes visible to others.
    await stock_events.broadcast(result.changes)

    return ReservationOut(
        orderId=order_id,
        items=[
            ReservationItemOut(
                productId=product.id,
                sku=product.sku,
                name=product.nombre,
                unitPrice=f"{product.precio_venta:.2f}",
                quantity=quantity,
                stock=stock,
            )
            for product, quantity, stock in result.items
        ],
    )
