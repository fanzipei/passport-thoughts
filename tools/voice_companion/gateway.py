"""Standalone Passport voice gateway. Put behind a TLS reverse proxy."""
from __future__ import annotations

import asyncio
import hmac
import os
from pathlib import Path
import re

from aiohttp import WSMsgType, web
from dotenv import dotenv_values

from companion import Companion, Kimi, Speech

MAX_FRAME = 244


class GatewayLink:
    mtu_size = 247

    def __init__(self, ws):
        self.ws = ws

    @property
    def is_connected(self):
        return not self.ws.closed

    async def write_gatt_char(self, _, data, response=True):
        if not 3 <= len(data) <= MAX_FRAME:
            raise ValueError("Gateway frame size is outside the protocol")
        await self.ws.send_bytes(data)


def create_app(companion, token, warm_speech=False):
    if not re.fullmatch(r"[0-9A-Za-z_-]{24,96}", token or ""):
        raise ValueError("Set PASSPORT_GATEWAY_TOKEN to a random URL-safe token of 24–96 characters")
    owner = asyncio.Lock()

    async def voice(request):
        authorization = request.headers.get("Authorization", "").encode("utf-8")
        if not hmac.compare_digest(authorization, ("Bearer " + token).encode()):
            raise web.HTTPUnauthorized()
        if owner.locked():
            raise web.HTTPConflict(text="Passport already connected")
        async with owner:
            ws = web.WebSocketResponse(heartbeat=30, max_msg_size=MAX_FRAME, compress=False)
            await ws.prepare(request)
            try:
                async for msg in ws:
                    if msg.type == WSMsgType.BINARY:
                        if not 3 <= len(msg.data) <= MAX_FRAME:
                            await ws.close(code=1002)
                            break
                        await companion.handle(GatewayLink(ws), msg.data)
                    elif msg.type == WSMsgType.TEXT:
                        await ws.close(code=1003)
                        break
            finally:
                companion.cancel()
                companion.recording = None
            return ws

    async def warm(_):
        await asyncio.to_thread(companion.speech.load)

    app = web.Application(client_max_size=4096)
    if warm_speech:
        app.on_startup.append(warm)
    app.router.add_get("/voice", voice)
    return app


def main():
    env = Path(os.environ.get("PASSPORT_ENV_FILE", ".env"))
    config = dotenv_values(env, interpolate=False)
    token = os.environ.get("PASSPORT_GATEWAY_TOKEN", config.get("PASSPORT_GATEWAY_TOKEN"))
    companion = Companion(Kimi(env), Speech(os.environ.get("PASSPORT_SPEECH_MODEL", "base")))
    app = create_app(companion, token, warm_speech=True)
    web.run_app(app, host=os.environ.get("PASSPORT_BIND", "127.0.0.1"),
                port=int(os.environ.get("PASSPORT_PORT", "8765")), access_log=None)


if __name__ == "__main__":
    main()
