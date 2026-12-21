# airi-server

Self-hostable relay that gives each paired airi phone a public MCP URL. The phone dials out over WSS, so no port forwarding or VPN app is needed. Design: [../docs/ARCHITECTURE.md](../docs/ARCHITECTURE.md#7-airi-server-relay).

```bash
uv sync
uv run pytest
uv run airi-server   # listens on :8080
```
