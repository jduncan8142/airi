"""Blocks client IPs that keep failing device authentication (401 from the phone)."""

from __future__ import annotations

import time
from collections import defaultdict, deque


class AuthFailureLimiter:
    def __init__(self, limit: int, window: float) -> None:
        self.limit = limit
        self.window = window
        self._fails: dict[str, deque[float]] = defaultdict(deque)

    def _prune(self, ip: str, now: float) -> deque[float]:
        q = self._fails[ip]
        while q and now - q[0] > self.window:
            q.popleft()
        if not q:
            self._fails.pop(ip, None)
        return q

    def blocked(self, ip: str) -> bool:
        return len(self._prune(ip, time.monotonic())) >= self.limit

    def record_failure(self, ip: str) -> None:
        now = time.monotonic()
        self._prune(ip, now)
        self._fails[ip].append(now)
