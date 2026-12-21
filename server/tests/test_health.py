from fastapi.testclient import TestClient

from airi_server.main import app

client = TestClient(app)


def test_healthz():
    r = client.get("/healthz")
    assert r.status_code == 200
    assert r.json()["status"] == "ok"


def test_offline_device_returns_503():
    r = client.post("/d/abc/mcp", json={})
    assert r.status_code == 503
    assert r.json()["error"] == "device_offline"
