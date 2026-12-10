from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Query, status
from sqlalchemy.orm import Session

from app.api.deps import get_db
from app.crud.product import get_products_by_ids
from app.models.product import Product
from app.schemas.internal import InternalProduct, InternalProductList

MAX_LOOKUP_IDS = 100

router = APIRouter(tags=["Internal"])


def _parse_ids(raw: str) -> list[UUID]:
    parts = raw.split(",")

    if not 1 <= len(parts) <= MAX_LOOKUP_IDS:
        raise _invalid_ids()

    try:
        parsed = [UUID(part.strip()) for part in parts]
    except ValueError:
        raise _invalid_ids()

    # Preserve the request order while dropping duplicates.
    return list(dict.fromkeys(parsed))


def _invalid_ids() -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
        detail=f"ids must contain 1 to {MAX_LOOKUP_IDS} valid UUIDs",
    )


def _to_internal(product: Product) -> InternalProduct:
    return InternalProduct(
        productId=product.id,
        sku=product.sku,
        name=product.nombre,
        unitPrice=f"{product.precio_venta:.2f}",
        stock=product.stock,
        active=product.estado and product.fecha_eliminacion is None,
    )


@router.get("/products", response_model=InternalProductList)
def lookup_products(
    ids: str = Query(description="Comma separated product ids (1 to 100)"),
    db: Session = Depends(get_db),
) -> InternalProductList:
    product_ids = _parse_ids(ids)
    products = get_products_by_ids(db, product_ids)

    return InternalProductList(items=[_to_internal(p) for p in products])
