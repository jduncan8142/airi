"""Runtime configuration, read from environment variables."""

from __future__ import annotations

import os
from dataclasses import dataclass, field


@dataclass(frozen=True)
class Settings:
    #: Public base URL agents use, e.g. https://relay.example.com (no trailing slash).
    public_url: str = "http://localhost:8080"
    #: SQLite database path.
    db_path: str = "airi-server.db"
    #: How long to wait for the phone to start answering a request (seconds). Covers
    #: on-device confirmations (30 s) plus the owner-presence hold (30 s).
    response_timeout: float = 120.0
    #: Max request body forwarded to a device (bytes).
    max_body: int = 10 * 1024 * 1024
    #: Failed-auth responses (401) allowed per client IP per window before 429s.
    auth_fail_limit: int = 20
    auth_fail_window: float = 600.0
    #: Seconds a device has to answer the tunnel challenge.
    challenge_timeout: float = 10.0
    #: Trust X-Forwarded-For from the reverse proxy for client IPs.
    trust_proxy: bool = True
    extra: dict[str, str] = field(default_factory=dict)

    @classmethod
    def from_env(cls) -> Settings:
        env = os.environ
        return cls(
            public_url=env.get("AIRI_PUBLIC_URL", cls.public_url).rstrip("/"),
            db_path=env.get("AIRI_DB", cls.db_path),
            response_timeout=float(env.get("AIRI_RESPONSE_TIMEOUT", cls.response_timeout)),
            trust_proxy=env.get("AIRI_TRUST_PROXY", "1") not in ("0", "false", "no"),
        )
