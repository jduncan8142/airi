"""SQLite persistence: devices and one-time enrollment codes."""

from __future__ import annotations

import secrets
import sqlite3
import threading
import time
from dataclasses import dataclass

SCHEMA = """
CREATE TABLE IF NOT EXISTS devices (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    public_key TEXT NOT NULL,      -- base64 SubjectPublicKeyInfo (DER), EC P-256
    created REAL NOT NULL,
    last_seen REAL
);
CREATE TABLE IF NOT EXISTS enroll_codes (
    code TEXT PRIMARY KEY,
    expires REAL NOT NULL
);
"""

# Unambiguous alphabet for codes people may type.
_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"


def _device_id() -> str:
    # An id starting with "-" would be read as an option by `airi-server revoke <id>`.
    while True:
        did = secrets.token_urlsafe(16)
        if not did.startswith("-"):
            return did


@dataclass(frozen=True)
class Device:
    id: str
    name: str
    public_key: str
    created: float
    last_seen: float | None


class Store:
    def __init__(self, path: str) -> None:
        self._db = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        self._db.execute("PRAGMA journal_mode=WAL")
        self._db.executescript(SCHEMA)
        self._lock = threading.Lock()

    def close(self) -> None:
        self._db.close()

    # -- enrollment -------------------------------------------------------------

    def create_enroll_code(self, ttl: float = 600.0) -> str:
        raw = "".join(secrets.choice(_CODE_ALPHABET) for _ in range(10))
        code = f"{raw[:5]}-{raw[5:]}"
        with self._lock:
            self._db.execute("DELETE FROM enroll_codes WHERE expires < ?", (time.time(),))
            self._db.execute("INSERT INTO enroll_codes VALUES (?, ?)", (code, time.time() + ttl))
        return code

    def consume_enroll_code(self, code: str) -> bool:
        """Atomically uses a code. False if unknown, used or expired."""
        code = code.strip().upper()
        with self._lock:
            row = self._db.execute(
                "DELETE FROM enroll_codes WHERE code = ? RETURNING expires", (code,)
            ).fetchone()
        return row is not None and row[0] >= time.time()

    # -- devices ----------------------------------------------------------------

    def add_device(self, name: str, public_key: str) -> Device:
        device = Device(_device_id(), name[:80], public_key, time.time(), None)
        with self._lock:
            self._db.execute(
                "INSERT INTO devices VALUES (?, ?, ?, ?, ?)",
                (device.id, device.name, device.public_key, device.created, None),
            )
        return device

    def get_device(self, device_id: str) -> Device | None:
        row = self._db.execute("SELECT * FROM devices WHERE id = ?", (device_id,)).fetchone()
        return Device(*row) if row else None

    def list_devices(self) -> list[Device]:
        return [Device(*r) for r in self._db.execute("SELECT * FROM devices ORDER BY created")]

    def touch(self, device_id: str) -> None:
        with self._lock:
            self._db.execute(
                "UPDATE devices SET last_seen = ? WHERE id = ?", (time.time(), device_id)
            )

    def remove_device(self, device_id: str) -> bool:
        with self._lock:
            return self._db.execute("DELETE FROM devices WHERE id = ?", (device_id,)).rowcount > 0
