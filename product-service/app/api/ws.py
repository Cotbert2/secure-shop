import asyncio
import json

from fastapi import APIRouter, HTTPException, WebSocket, WebSocketDisconnect, status

from app.clients.user_service import validate_user_token
from app.core.config import settings
from app.services.stock_events import stock_events

ws_router = APIRouter()


class _AuthFailed(Exception):
    pass


async def _authenticate(websocket: WebSocket) -> None:
    """Wait for {"type": "auth", "token": ...} and validate the token.

    Tokens only travel in the first message, never in the URL, so they cannot
    leak through access logs or proxies.
    """
    try:
        frame = await asyncio.wait_for(
            websocket.receive(),
            timeout=settings.WS_AUTH_TIMEOUT_SECONDS,
        )
    except asyncio.TimeoutError:
        raise _AuthFailed()

    if frame.get("type") == "websocket.disconnect":
        raise WebSocketDisconnect(frame.get("code", 1000))

    text = frame.get("text")
    if text is None:
        raise _AuthFailed()

    try:
        message = json.loads(text)
    except ValueError:
        raise _AuthFailed()

    if not isinstance(message, dict) or message.get("type") != "auth":
        raise _AuthFailed()

    token = message.get("token")
    if not isinstance(token, str) or not token:
        raise _AuthFailed()

    try:
        await validate_user_token(
            client=websocket.app.state.user_service_client,
            token=token,
        )
    except HTTPException:
        raise _AuthFailed()


@ws_router.websocket("/ws/stock")
async def stock_socket(websocket: WebSocket) -> None:
    origin = websocket.headers.get("origin")
    if origin is not None and origin not in settings.ws_allowed_origins:
        # Closing before accept() refuses the handshake.
        await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
        return

    await websocket.accept()

    try:
        await _authenticate(websocket)
    except _AuthFailed:
        await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
        return
    except WebSocketDisconnect:
        return

    await websocket.send_json({"type": "auth.ok"})

    # Only authenticated sockets are ever registered for broadcasts.
    stock_events.register(websocket)

    try:
        # Clients only listen; incoming frames are read to detect disconnects.
        while True:
            frame = await websocket.receive()
            if frame["type"] == "websocket.disconnect":
                break
    except WebSocketDisconnect:
        pass
    finally:
        stock_events.unregister(websocket)
