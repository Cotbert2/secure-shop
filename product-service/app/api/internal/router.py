from fastapi import APIRouter, Depends

from app.api.internal.products import router as products_router
from app.api.internal.stock import router as stock_router
from app.security.service_token import require_service_token

# Internal endpoints are never routed by the gateway; every route mounted here
# requires the X-Service-Token header.
internal_router = APIRouter(
    prefix="/internal/v1",
    dependencies=[Depends(require_service_token)],
)

internal_router.include_router(products_router)
internal_router.include_router(stock_router)
