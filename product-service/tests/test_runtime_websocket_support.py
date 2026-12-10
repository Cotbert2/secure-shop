"""The production server must be able to accept websocket upgrades.

Starlette's TestClient handles websockets in-process, so the websocket
tests pass even when uvicorn has no websocket implementation installed.
In that case the real server rejects every upgrade with "Unsupported
upgrade request". This test checks the runtime dependency directly.
"""

import uvicorn


async def _noop_app(scope, receive, send):
    return None


def test_uvicorn_loads_a_websocket_protocol_implementation():
    config = uvicorn.Config(_noop_app, ws="auto", lifespan="off")

    config.load()

    assert config.ws_protocol_class is not None
