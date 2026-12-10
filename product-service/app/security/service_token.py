import hmac

from fastapi import Header, HTTPException, status

from app.core.config import settings


async def require_service_token(
    x_service_token: str | None = Header(default=None),
) -> None:
    """Authenticate service-to-service calls.

    Every failure (missing header, wrong token, token not configured) returns
    the same generic 401 so the response never reveals which check failed.
    """
    expected = settings.PRODUCTS_SERVICE_TOKEN

    if not expected or not x_service_token:
        raise _unauthorized()

    if not hmac.compare_digest(
        x_service_token.encode("utf-8"),
        expected.encode("utf-8"),
    ):
        raise _unauthorized()


def _unauthorized() -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_401_UNAUTHORIZED,
        detail="Unauthorized",
    )
