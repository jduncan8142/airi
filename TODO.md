# airi TODO

Plan agreed 2026-12-21. Design: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Step 1: Spec and scaffold
- [x] Architecture spec (`docs/ARCHITECTURE.md`)
- [x] Gradle project: `:core` (pure JVM: MCP server, bearer auth) and `:app` (Android)
- [x] Core: Ktor CIO + MCP Kotlin SDK stateless Streamable HTTP, `device_info` tool, tests
- [x] App skeleton: foreground service, accessibility service stub, mode toggle
- [x] `airi-server` FastAPI skeleton with tests
- [x] CI: core tests, debug APK build and artifact, server lint and tests
- [ ] First green CI run on the PR

## Step 2: Android core (LAN only)
- [ ] Setup wizard (mode, permissions, battery-optimisation exemption)
- [ ] Token in Keystore-backed storage; QR pairing payload; optional LAN listener with TLS
- [ ] `screen_read` (pruned tree, refs, epoch, compact text) + `screen_screenshot` (annotate)
- [ ] `ui_tap`, `ui_type`, `ui_swipe`, `ui_scroll`, `ui_key`, `ui_wait`, `app_list`, `app_launch`
- [ ] Presence detection + hold/confirm/deny policy; overlay pill; kill switch tile
- [ ] Audit log

## Step 3: Data tools
- [ ] Notifications (list/open/dismiss/reply)
- [ ] SMS (threads/read/send)
- [ ] Location
- [ ] Files (MediaStore, SAF, optional all-files)
- [ ] Per-tool allow/confirm/deny UI
- [ ] Stretch: call log, dial, contacts

## Step 4: airi-server relay
- [ ] Tunnel protocol + device-key auth
- [ ] `/d/{id}/mcp` forwarding with streaming
- [ ] OAuth 2.1 (metadata, authorize, token, CIMD + DCR fallback)
- [ ] Grant approval on phone; device-bound tokens
- [ ] Container image + deploy docs
