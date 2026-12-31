# airi

AI Remote Interface: an Android app that exposes the phone as an MCP server, so AI agents can operate it. It works in two modes: **user mode** (acting on your own phone, with minimal impact on you) and **agent mode** (the agent's own dedicated phone).

- `android/`: the app (Kotlin). `:core` holds the MCP server and is pure JVM; `:app` is the Android shell.
- `server/`: `airi-server`, a self-hostable relay that gives each phone a public MCP URL without a VPN or port forwarding.
- `docs/ARCHITECTURE.md`: design, tool catalog, security model.
- `TODO.md`: progress.

Status: all 4 planned steps are built: screen and UI control, data tools (notifications, SMS, contacts, calls, location, files) and the self-hosted internet relay. On-device testing is next.

## Try it
1. Download the APK from the newest [release](https://github.com/jduncan8142/airi/releases) on your phone and install it. (Maintainers: see [docs/RELEASING.md](docs/RELEASING.md).)
2. Open airi and follow the setup wizard (mode, notifications, accessibility, battery).
3. On a computer connected by USB: `adb forward tcp:8765 tcp:8765`.
4. In the app, tap **Connect an agent**, reveal the token, and copy the Claude Code command, e.g.
   `claude mcp add --transport http airi http://127.0.0.1:8765/mcp --header "Authorization: Bearer <token>"`.
5. Ask the agent to call `device_info`, then `screen_read`.

For access from anywhere, deploy the relay ([server/README.md](server/README.md)), run `airi-server enroll`, and paste the result into **Remote access** in the app.
