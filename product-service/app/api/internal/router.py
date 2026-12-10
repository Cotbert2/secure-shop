from fastapi import APIRouter, Depends

from app.security.service_token import require_service_token

# Internal endpoints are never routed by the gateway; every route mounted here
# requires the X-Service-Token header.
internal_router = APIRouter(
    prefix="/internal/v1",
    dependencies=[Depends(require_service_token)],
)
