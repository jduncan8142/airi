"""Device tunnels: one authenticated WebSocket per phone, multiplexing HTTP exchanges.

Frames are JSON text messages:

  relay -> device  {"t":"challenge","nonce":B64}
  device -> relay  {"t":"auth","device_id":ID,"sig":B64}       sig over nonce || device_id
  relay -> device  {"t":"ready"}
  relay -> device  {"t":"req","id":N,"method":M,"path":P,"headers":{..},"body":B64}
  device -> relay  {"t":"res","id":N,"status":S,"headers":{..}}
  device -> relay  {"t":"data","id":N,"body":B64}               zero or more
  device -> relay  {"t":"end","id":N}                           or {"t":"error","id":N,"message":..}
  relay -> device  {"t":"cancel","id":N}                        agent went away
"""

from __future__ import annotations

import asyncio
import base64
import contextlib
import itertools
import json
import logging
from collections.abc import AsyncIterator
from dataclasses import dataclass, field

from fastapi import WebSocket

log = logging.getLogger("airi.tunnel")


class DeviceOffline(Exception):
    pass


class DeviceTimeout(Exception):
    pass


@dataclass
class Exchange:
    status: int
    headers: dict[str, str]
    body: AsyncIterator[bytes]


@dataclass
class DeviceConnection:
    device_id: str
    ws: WebSocket
    pending: dict[int, asyncio.Queue[dict | None]] = field(default_factory=dict)
    send_lock: asyncio.Lock = field(default_factory=asyncio.Lock)
    closed: bool = False

    async def send(self, frame: dict) -> None:
        async with self.send_lock:
            await self.ws.send_text(json.dumps(frame, separators=(",", ":")))

    def fail_all(self) -> None:
        self.closed = True
        for q in self.pending.values():
            q.put_nowait(None)
        self.pending.clear()


class TunnelHub:
    def __init__(self) -> None:
        self._conns: dict[str, DeviceConnection] = {}
        self._ids = itertools.count(1)

    def is_online(self, device_id: str) -> bool:
        return device_id in self._conns

    async def attach(self, conn: DeviceConnection) -> None:
        old = self._conns.get(conn.device_id)
        self._conns[conn.device_id] = conn
        if old is not None:
            log.info("device %s reconnected; closing previous tunnel", conn.device_id)
            old.fail_all()
            with contextlib.suppress(Exception):
                await old.ws.close(code=4000, reason="replaced")

    def detach(self, conn: DeviceConnection) -> bool:
        """Removes ``conn``; returns False if a newer tunnel had already replaced it."""
        current = self._conns.get(conn.device_id) is conn
        if current:
            del self._conns[conn.device_id]
        conn.fail_all()
        return current

    async def pump(self, conn: DeviceConnection) -> None:
        """Reads frames from the device until it disconnects."""
        while True:
            frame = json.loads(await conn.ws.receive_text())
            q = conn.pending.get(frame.get("id")) if isinstance(frame, dict) else None
            if q is not None:
                q.put_nowait(frame)

    async def exchange(
        self,
        device_id: str,
        method: str,
        path: str,
        headers: dict[str, str],
        body: bytes,
        timeout: float,
    ) -> Exchange:
        conn = self._conns.get(device_id)
        if conn is None or conn.closed:
            raise DeviceOffline(device_id)
        rid = next(self._ids)
        q: asyncio.Queue[dict | None] = asyncio.Queue()
        conn.pending[rid] = q
        await conn.send(
            {
                "t": "req",
                "id": rid,
                "method": method,
                "path": path,
                "headers": headers,
                "body": base64.b64encode(body).decode(),
            }
        )

        async def cancel() -> None:
            conn.pending.pop(rid, None)
            if not conn.closed:
                with contextlib.suppress(Exception):
                    await conn.send({"t": "cancel", "id": rid})

        try:
            first = await asyncio.wait_for(q.get(), timeout)
        except TimeoutError:
            await cancel()
            raise DeviceTimeout(device_id) from None
        if first is None:
            raise DeviceOffline(device_id)
        if first.get("t") == "error":
            conn.pending.pop(rid, None)
            return Exchange(
                502, {"content-type": "text/plain"}, _once(first.get("message", "").encode())
            )
        if first.get("t") != "res":
            await cancel()
            raise DeviceOffline(device_id)

        async def stream() -> AsyncIterator[bytes]:
            finished = False
            try:
                while True:
                    f = await asyncio.wait_for(q.get(), timeout)
                    if f is None or f.get("t") in ("end", "error"):
                        finished = True
                        return
                    if f.get("t") == "data":
                        yield base64.b64decode(f.get("body", ""))
            except TimeoutError:
                return
            finally:
                if finished:
                    conn.pending.pop(rid, None)
                else:
                    await cancel()

        return Exchange(int(first.get("status", 502)), dict(first.get("headers") or {}), stream())


async def _once(data: bytes) -> AsyncIterator[bytes]:
    yield data
