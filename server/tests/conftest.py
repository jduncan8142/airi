import asyncio
import base64
import json
import socket
import threading
import time

import pytest
import uvicorn
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from airi_server.config import Settings
from airi_server.main import create_app
from airi_server.store import Store


@pytest.fixture
def anyio_backend():
    return "asyncio"


def _free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Relay:
    def __init__(self, tmp_path, **overrides):
        self.port = _free_port()
        self.base = f"http://127.0.0.1:{self.port}"
        self.settings = Settings(
            public_url="https://relay.test",
            db_path=str(tmp_path / "relay.db"),
            trust_proxy=False,
            **overrides,
        )
        self.store = Store(self.settings.db_path)
        app = create_app(self.settings, self.store)
        self.server = uvicorn.Server(
            uvicorn.Config(
                app, host="127.0.0.1", port=self.port, log_level="warning", proxy_headers=False
            )
        )
        self.thread = threading.Thread(target=self.server.run, daemon=True)

    def __enter__(self):
        self.thread.start()
        deadline = time.time() + 10
        while not self.server.started:
            if time.time() > deadline:
                raise RuntimeError("relay did not start")
            time.sleep(0.02)
        return self

    def __exit__(self, *exc):
        self.server.should_exit = True
        self.thread.join(5)


@pytest.fixture
def relay(tmp_path):
    with Relay(tmp_path) as r:
        yield r


@pytest.fixture
def make_relay(tmp_path):
    started = []

    def make(**overrides):
        r = Relay(tmp_path, **overrides).__enter__()
        started.append(r)
        return r

    yield make
    for r in started:
        r.__exit__(None, None, None)


class FakePhone:
    """Plays the device side of the tunnel with a real P-256 key."""

    def __init__(self):
        self.key = ec.generate_private_key(ec.SECP256R1())
        spki = self.key.public_key().public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo
        )
        self.public_key = base64.b64encode(spki).decode()
        self.device_id = None
        self.requests = []

    def sign(self, nonce: bytes, device_id: str) -> str:
        sig = self.key.sign(nonce + device_id.encode(), ec.ECDSA(hashes.SHA256()))
        return base64.b64encode(sig).decode()

    async def connect(self, relay: Relay, device_id=None, sign_with=None):
        import websockets

        ws = await websockets.connect(f"ws://127.0.0.1:{relay.port}/v1/tunnel")
        challenge = json.loads(await ws.recv())
        nonce = base64.b64decode(challenge["nonce"])
        did = device_id or self.device_id
        signer = sign_with or self
        await ws.send(json.dumps({"t": "auth", "device_id": did, "sig": signer.sign(nonce, did)}))
        return ws

    async def serve(self, ws, handler):
        """Answers req frames with handler(req) -> (status, headers, [chunks])."""
        async for raw in ws:
            f = json.loads(raw)
            if f.get("t") != "req":
                continue
            self.requests.append(f)
            status, headers, chunks = await handler(f)
            await ws.send(
                json.dumps({"t": "res", "id": f["id"], "status": status, "headers": headers})
            )
            for c in chunks:
                await ws.send(
                    json.dumps({"t": "data", "id": f["id"], "body": base64.b64encode(c).decode()})
                )
                await asyncio.sleep(0)
            await ws.send(json.dumps({"t": "end", "id": f["id"]}))


@pytest.fixture
def phone():
    return FakePhone()
