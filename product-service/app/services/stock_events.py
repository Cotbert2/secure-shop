import asyncio
import logging
from dataclasses import dataclass
from datetime import datetime, timezone
from uuid import UUID

from fastapi import WebSocket

logger = logging.getLogger(__name__)

SEND_TIMEOUT_SECONDS = 5.0


@dataclass(frozen=True)
class StockChange:
    product_id: UUID
    sku: str
    stock: int


class StockEventManager:
    """Fans stock events out to the authenticated websocket connections.

    State lives in this process. That is correct because the Dockerfile runs a
    single uvicorn process (no --workers); with several workers each one would
    only reach its own sockets and a shared broker would be needed.
    """

    def __init__(self) -> None:
        self._connections: set[WebSocket] = set()

    @property
    def connection_count(self) -> int:
        return len(self._connections)

    def register(self, websocket: WebSocket) -> None:
        self._connections.add(websocket)

    def unregister(self, websocket: WebSocket) -> None:
        self._connections.discard(websocket)

    async def broadcast(self, changes: list[StockChange]) -> None:
        if not changes or not self._connections:
            return

        at = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        events = [
            {
                "type": "stock.updated",
                "productId": str(change.product_id),
                "sku": change.sku,
                "stock": change.stock,
                "at": at,
            }
            for change in changes
        ]

        for websocket in list(self._connections):
            try:
                for event in events:
                    await asyncio.wait_for(
                        websocket.send_json(event),
                        timeout=SEND_TIMEOUT_SECONDS,
                    )
            except Exception:
                # A dead or stalled client must never fail a reservation that
                # is already committed.
                logger.warning("Dropping stock websocket connection after a send failure")
                self.unregister(websocket)


stock_events = StockEventManager()
