"""airi-server: gives each paired phone a public MCP URL over an outbound tunnel.

The phone dials out to /v1/tunnel and proves possession of the key it registered with.
Agents call /d/{device_id}/mcp; requests are forwarded verbatim, so the phone's own
bearer-token check and policy engine stay the authority. See docs/ARCHITECTURE.md §7.
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import json
import logging
import secrets
import sys
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request, WebSocket, WebSocketDisconnect
from fastapi.responses import JSONResponse, Response, StreamingResponse
from pydantic import BaseModel

from airi_server import __version__
from airi_server.config import Settings
from airi_server.crypto import BadKey, challenge_message, load_p256_public_key, verify
from airi_server.ratelimit import AuthFailureLimiter
from airi_server.store import Store
from airi_server.tunnel import DeviceConnection, DeviceOffline, DeviceTimeout, TunnelHub

log = logging.getLogger("airi.server")

HOP_BY_HOP = {
    "connection",
    "keep-alive",
    "proxy-authenticate",
    "proxy-authorization",
    "te",
    "trailer",
    "transfer-encoding",
    "upgrade",
    "host",
    "content-length",
}


class RegisterRequest(BaseModel):
    code: str
    name: str
    public_key: str


def client_ip(request: Request, settings: Settings) -> str:
    """Client IP for rate limiting.

    Behind one reverse proxy (Caddy, Nginx Proxy Manager) the proxy appends the real peer
    to X-Forwarded-For, so the right-most entry is the only one a client can't forge.
    """
    if settings.trust_proxy:
        fwd = request.headers.get("x-forwarded-for")
        if fwd:
            last = fwd.split(",")[-1].strip()
            if last:
                return last
    return request.client.host if request.client else "unknown"


def create_app(settings: Settings | None = None, store: Store | None = None) -> FastAPI:
    settings = settings or Settings.from_env()
    store = store or Store(settings.db_path)
    hub = TunnelHub()
    limiter = AuthFailureLimiter(settings.auth_fail_limit, settings.auth_fail_window)

    @asynccontextmanager
    async def lifespan(_: FastAPI):
        yield
        store.close()

    app = FastAPI(
        title="airi-server", version=__version__, lifespan=lifespan, docs_url=None, redoc_url=None
    )
    app.state.settings = settings
    app.state.store = store
    app.state.hub = hub

    @app.get("/healthz")
    def healthz() -> dict[str, str]:
        return {"status": "ok", "version": __version__}

    @app.post("/v1/devices/register")
    def register(req: RegisterRequest) -> JSONResponse:
        try:
            load_p256_public_key(req.public_key)
        except BadKey as e:
            return JSONResponse({"error": "bad_key", "message": str(e)}, status_code=400)
        if not store.consume_enroll_code(req.code):
            return JSONResponse(
                {"error": "bad_code", "message": "Enrollment code is invalid, used or expired"}, 403
            )
        device = store.add_device(req.name or "phone", req.public_key)
        log.info("registered device %s (%s)", device.id, device.name)
        return JSONResponse(
            {"device_id": device.id, "mcp_url": f"{settings.public_url}/d/{device.id}/mcp"},
            status_code=201,
        )

    @app.websocket("/v1/tunnel")
    async def tunnel(ws: WebSocket) -> None:
        await ws.accept()
        nonce = secrets.token_bytes(32)
        await ws.send_text(
            json.dumps({"t": "challenge", "nonce": base64.b64encode(nonce).decode()})
        )
        try:
            auth = json.loads(await asyncio.wait_for(ws.receive_text(), settings.challenge_timeout))
        except (TimeoutError, WebSocketDisconnect, ValueError):
            await _close(ws, 4001, "auth timeout")
            return
        device_id = str(auth.get("device_id", "")) if isinstance(auth, dict) else ""
        device = store.get_device(device_id) if device_id else None
        if (
            device is None
            or auth.get("t") != "auth"
            or not verify(
                device.public_key, challenge_message(nonce, device_id), str(auth.get("sig", ""))
            )
        ):
            await _close(ws, 4003, "auth failed")
            return
        conn = DeviceConnection(device_id, ws)
        await hub.attach(conn)
        store.touch(device_id)
        await conn.send({"t": "ready"})
        log.info("device %s online", device_id)
        try:
            await hub.pump(conn)
        except (WebSocketDisconnect, RuntimeError, ValueError):
            pass
        finally:
            if hub.detach(conn):
                store.touch(device_id)
                log.info("device %s offline", device_id)
            else:
                log.info("device %s previous tunnel closed (replaced)", device_id)

    @app.api_route("/d/{device_id}/mcp", methods=["GET", "POST", "DELETE"])
    async def device_mcp(device_id: str, request: Request) -> Response:
        ip = client_ip(request, settings)
        if limiter.blocked(ip):
            return JSONResponse(
                {"error": "rate_limited"}, status_code=429, headers={"Retry-After": "600"}
            )
        if store.get_device(device_id) is None:
            return JSONResponse({"error": "unknown_device"}, status_code=404)
        body = await request.body()
        if len(body) > settings.max_body:
            return JSONResponse({"error": "body_too_large"}, status_code=413)
        headers = {k: v for k, v in request.headers.items() if k.lower() not in HOP_BY_HOP}
        headers["x-forwarded-for"] = ip
        try:
            ex = await hub.exchange(
                device_id, request.method, "/mcp", headers, body, settings.response_timeout
            )
        except DeviceOffline:
            return JSONResponse(
                {"error": "device_offline"}, status_code=503, headers={"Retry-After": "30"}
            )
        except DeviceTimeout:
            return JSONResponse({"error": "device_timeout"}, status_code=504)
        if ex.status == 401:
            limiter.record_failure(ip)
        out_headers = {k: v for k, v in ex.headers.items() if k.lower() not in HOP_BY_HOP}
        return StreamingResponse(ex.body, status_code=ex.status, headers=out_headers)

    return app


async def _close(ws: WebSocket, code: int, reason: str) -> None:
    try:
        await ws.close(code=code, reason=reason)
    except RuntimeError:
        pass


# -- CLI ------------------------------------------------------------------------


def run(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(prog="airi-server")
    sub = parser.add_subparsers(dest="cmd")
    serve = sub.add_parser("serve", help="run the relay (default)")
    serve.add_argument("--host", default="0.0.0.0")
    serve.add_argument("--port", type=int, default=8080)
    enroll = sub.add_parser("enroll", help="create a one-time code to pair a phone")
    enroll.add_argument("--ttl", type=int, default=600, help="seconds the code stays valid")
    sub.add_parser("devices", help="list paired phones")
    revoke = sub.add_parser("revoke", help="unpair a phone")
    revoke.add_argument("device_id")
    args = parser.parse_args(argv)
    settings = Settings.from_env()

    if args.cmd in (None, "serve"):
        import uvicorn

        logging.basicConfig(level=logging.INFO, format="%(asctime)s %(name)s %(message)s")
        uvicorn.run(
            create_app(settings),
            host=getattr(args, "host", "0.0.0.0"),
            port=getattr(args, "port", 8080),
            # client_ip() reads X-Forwarded-For itself; uvicorn only trusts 127.0.0.1,
            # which never matches a proxy in another container.
            proxy_headers=False,
            ws_ping_interval=30,
            ws_ping_timeout=30,
        )
        return

    store = Store(settings.db_path)
    try:
        if args.cmd == "enroll":
            code = store.create_enroll_code(args.ttl)
            print(f"Code: {code}  (valid {args.ttl // 60} min, single use)")
            print(
                f"In airi on the phone: Remote access, then paste:\nairi://enroll?relay={settings.public_url}&code={code}"
            )
        elif args.cmd == "devices":
            for d in store.list_devices():
                print(f"{d.id}  {d.name}  {settings.public_url}/d/{d.id}/mcp")
        elif args.cmd == "revoke":
            ok = store.remove_device(args.device_id)
            print("revoked" if ok else "no such device")
            if not ok:
                sys.exit(1)
    finally:
        store.close()


if __name__ == "__main__":
    run()
