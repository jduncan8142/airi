import asyncio
import base64
import json
import logging
import time

import httpx
import pytest
from websockets.exceptions import ConnectionClosed

from airi_server.main import run


def register(relay, phone, code=None, name="Pixel"):
    code = code or relay.store.create_enroll_code()
    r = httpx.post(
        f"{relay.base}/v1/devices/register",
        json={"code": code, "name": name, "public_key": phone.public_key},
    )
    if r.status_code == 201:
        phone.device_id = r.json()["device_id"]
    return r


def test_healthz(relay):
    assert httpx.get(f"{relay.base}/healthz").json()["status"] == "ok"


def test_register_consumes_code_once(relay, phone):
    code = relay.store.create_enroll_code()
    r = register(relay, phone, code)
    assert r.status_code == 201
    assert r.json()["mcp_url"] == f"https://relay.test/d/{phone.device_id}/mcp"
    assert register(relay, phone, code).status_code == 403


def test_register_rejects_expired_code_and_bad_key(relay, phone):
    code = relay.store.create_enroll_code(ttl=-1)
    assert register(relay, phone, code).status_code == 403
    r = httpx.post(
        f"{relay.base}/v1/devices/register",
        json={
            "code": relay.store.create_enroll_code(),
            "name": "x",
            "public_key": base64.b64encode(b"nope").decode(),
        },
    )
    assert r.status_code == 400


def test_unknown_and_offline_device(relay, phone):
    assert httpx.post(f"{relay.base}/d/nope/mcp", json={}).status_code == 404
    register(relay, phone)
    r = httpx.post(f"{relay.base}/d/{phone.device_id}/mcp", json={})
    assert r.status_code == 503
    assert r.json()["error"] == "device_offline"


@pytest.mark.anyio
async def test_tunnel_rejects_wrong_key(relay, phone):
    from tests.conftest import FakePhone

    register(relay, phone)
    impostor = FakePhone()
    ws = await impostor.connect(relay, device_id=phone.device_id)
    with pytest.raises(ConnectionClosed):
        await asyncio.wait_for(ws.recv(), 5)
    assert ws.close_code == 4003


@pytest.mark.anyio
async def test_round_trip_streams_and_forwards_headers(relay, phone):
    register(relay, phone)
    ws = await phone.connect(relay)
    assert json.loads(await ws.recv())["t"] == "ready"

    async def handler(req):
        body = base64.b64decode(req["body"])
        assert req["method"] == "POST" and req["path"] == "/mcp"
        assert req["headers"]["authorization"] == "Bearer secret"
        assert "host" not in req["headers"]
        return (
            200,
            {"content-type": "text/event-stream"},
            [b"data: one\n\n", b"data: " + body + b"\n\n"],
        )

    serving = asyncio.create_task(phone.serve(ws, handler))
    async with httpx.AsyncClient() as client:
        r = await client.post(
            f"{relay.base}/d/{phone.device_id}/mcp",
            content=b"ping",
            headers={"Authorization": "Bearer secret"},
        )
    assert r.status_code == 200
    assert r.headers["content-type"].startswith("text/event-stream")
    assert r.text == "data: one\n\ndata: ping\n\n"
    serving.cancel()
    await ws.close()


@pytest.mark.anyio
async def test_concurrent_requests_are_multiplexed(relay, phone):
    register(relay, phone)
    ws = await phone.connect(relay)
    await ws.recv()

    async def handler(req):
        body = base64.b64decode(req["body"])
        return 200, {"content-type": "text/plain"}, [body.upper()]

    serving = asyncio.create_task(phone.serve(ws, handler))
    async with httpx.AsyncClient() as client:
        rs = await asyncio.gather(
            *(
                client.post(f"{relay.base}/d/{phone.device_id}/mcp", content=f"m{i}".encode())
                for i in range(8)
            )
        )
    assert sorted(r.text for r in rs) == sorted(f"M{i}" for i in range(8))
    serving.cancel()
    await ws.close()


@pytest.mark.anyio
async def test_repeated_401_gets_rate_limited(make_relay, phone):
    relay = make_relay(auth_fail_limit=3)
    register(relay, phone)
    ws = await phone.connect(relay)
    await ws.recv()

    async def handler(req):
        return 401, {"content-type": "text/plain"}, [b"unauthorized"]

    serving = asyncio.create_task(phone.serve(ws, handler))
    async with httpx.AsyncClient() as client:
        codes = [
            (await client.post(f"{relay.base}/d/{phone.device_id}/mcp", content=b"x")).status_code
            for _ in range(5)
        ]
    assert codes == [401, 401, 401, 429, 429]
    assert len(phone.requests) == 3  # blocked requests never reach the phone
    serving.cancel()
    await ws.close()


@pytest.mark.anyio
async def test_rate_limit_ignores_spoofed_forwarded_for(make_relay, phone):
    """A client can prepend fake X-Forwarded-For entries; the proxy-added last one counts."""
    relay = make_relay(auth_fail_limit=2)
    register(relay, phone)
    ws = await phone.connect(relay)
    await ws.recv()

    async def handler(req):
        return 401, {"content-type": "text/plain"}, [b"unauthorized"]

    serving = asyncio.create_task(phone.serve(ws, handler))
    async with httpx.AsyncClient() as client:
        codes = [
            (
                await client.post(
                    f"{relay.base}/d/{phone.device_id}/mcp",
                    content=b"x",
                    headers={"x-forwarded-for": f"10.0.0.{i}, 203.0.113.7"},
                )
            ).status_code
            for i in range(4)
        ]
    assert codes == [401, 401, 429, 429]
    serving.cancel()
    await ws.close()


@pytest.mark.anyio
async def test_device_timeout(make_relay, phone):
    relay = make_relay(response_timeout=0.5)
    register(relay, phone)
    ws = await phone.connect(relay)
    await ws.recv()
    async with httpx.AsyncClient() as client:
        r = await client.post(f"{relay.base}/d/{phone.device_id}/mcp", content=b"x")
    assert r.status_code == 504
    # The phone is told to stop working on the abandoned request.
    frames = [json.loads(await asyncio.wait_for(ws.recv(), 2)) for _ in range(2)]
    assert [f["t"] for f in frames] == ["req", "cancel"]
    await ws.close()


@pytest.mark.anyio
async def test_reconnect_replaces_old_tunnel(relay, phone, caplog):
    caplog.set_level(logging.INFO)
    register(relay, phone)
    first = await phone.connect(relay)
    await first.recv()
    second = await phone.connect(relay)
    assert json.loads(await second.recv())["t"] == "ready"
    with pytest.raises(ConnectionClosed):
        await asyncio.wait_for(first.recv(), 5)
    assert first.close_code == 4000
    await asyncio.sleep(0.2)
    # The replaced tunnel closing must not log the device as offline.
    assert "previous tunnel closed" in caplog.text
    assert f"device {phone.device_id} offline" not in caplog.text
    await second.close()


def test_cli_enroll_devices_revoke(tmp_path, monkeypatch, capsys):
    monkeypatch.setenv("AIRI_DB", str(tmp_path / "cli.db"))
    monkeypatch.setenv("AIRI_PUBLIC_URL", "https://relay.test")
    run(["enroll"])
    out = capsys.readouterr().out
    assert "airi://enroll?relay=https://relay.test&code=" in out
    from airi_server.store import Store

    s = Store(str(tmp_path / "cli.db"))
    d = s.add_device("p", "k")
    s.close()
    run(["devices"])
    assert d.id in capsys.readouterr().out
    run(["revoke", d.id])
    assert "revoked" in capsys.readouterr().out


def test_device_id_never_starts_with_dash(tmp_path, monkeypatch):
    import airi_server.store as store_mod

    ids = iter(["-leading", "ok-id"])
    monkeypatch.setattr(store_mod.secrets, "token_urlsafe", lambda n: next(ids))
    s = store_mod.Store(str(tmp_path / "d.db"))
    assert s.add_device("p", "k").id == "ok-id"
    s.close()


def test_code_expiry_is_time_based(tmp_path):
    from airi_server.store import Store

    s = Store(str(tmp_path / "x.db"))
    code = s.create_enroll_code(ttl=0.2)
    time.sleep(0.3)
    assert not s.consume_enroll_code(code)
