# airi

AI Remote Interface: an Android app that exposes the phone as an MCP server, so AI agents can operate it. It works in two modes: **user mode** (acting on your own phone, with minimal impact on you) and **agent mode** (the agent's own dedicated phone).

- `android/`: the app (Kotlin). `:core` holds the MCP server and is pure JVM; `:app` is the Android shell.
- `server/`: `airi-server`, a self-hostable relay that gives each phone a public MCP URL without a VPN or port forwarding.
- `docs/ARCHITECTURE.md`: design, tool catalog, security model.
- `TODO.md`: progress.

Status: early scaffold. The MCP endpoint at `http://127.0.0.1:8765/mcp` serves `device_info` only.
