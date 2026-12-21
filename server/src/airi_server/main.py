"""airi-server relay (scaffold).

Step 4 implements: device tunnel at /v1/tunnel (WSS, device-key challenge auth),
agent endpoint /d/{device_id}/mcp, OAuth 2.1 metadata + endpoints, grant approval
round-trip to the phone. See docs/ARCHITECTURE.md section 7.
"""

from fastapi import FastAPI

from airi_server import __version__

app = FastAPI(title="airi-server", version=__version__)


@app.get("/healthz")
def healthz() -> dict[str, str]:
    return {"status": "ok", "version": __version__}


@app.api_route("/d/{device_id}/mcp", methods=["GET", "POST", "DELETE"], status_code=503)
def device_mcp(device_id: str) -> dict[str, str]:
    # Placeholder until the tunnel exists: behave like an offline device.
    return {"error": "device_offline", "device_id": device_id}


def run() -> None:
    import uvicorn

    uvicorn.run("airi_server.main:app", host="0.0.0.0", port=8080)
