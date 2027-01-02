# airi TODO

Plan agreed 2026-12-21. Design: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Step 1: Spec and scaffold
- [x] Architecture spec (`docs/ARCHITECTURE.md`)
- [x] Gradle project: `:core` (pure JVM: MCP server, bearer auth) and `:app` (Android)
- [x] Core: Ktor CIO + MCP Kotlin SDK stateless Streamable HTTP, `device_info` tool, tests
- [x] App skeleton: foreground service, accessibility service stub, mode toggle
- [x] `airi-server` FastAPI skeleton with tests
- [x] CI: core tests, debug APK build and artifact, server lint and tests
- [x] First green CI run on the PR

## Step 2: Android core (LAN only)
PR A (tools + policy):
- [x] Core UI model, compact formatter, ref/epoch validation, STALE_REF with fresh observation
- [x] `screen_read` + `screen_screenshot` (annotated refs)
- [x] `ui_tap`, `ui_type`, `ui_swipe`, `ui_scroll`, `ui_key`, `ui_wait`, `app_list`, `app_launch`
- [x] Policy engine: per-tool allow/confirm/deny, presence hold/confirm/deny, pause
- [x] Android: accessibility bridge, presence tracking, notification confirmations, overlay pill, QS pause tile
- [x] Audit log (memory + rotating file), shown in app
- [ ] On-device smoke test (needs a phone)

PR B (setup + pairing):
- [x] Setup wizard (mode, notifications, accessibility, battery exemption, presence policy)
- [x] Token encrypted with a Keystore AES-GCM key; rotation
- [x] Pairing screen: QR payload, `claude mcp add` command, mcpServers JSON
- [x] Optional LAN listener (plain HTTP + bearer, opt-in with warning; TLS comes via relay in step 4)
- [x] Browser Origin restricted to localhost (DNS-rebinding / CSRF guard)
- [x] Tool catalog + per-tool allow/confirm/deny screen

## Step 3: Data tools
- [x] Notifications (list active + 6h history, open, reply, action, dismiss)
- [x] SMS (threads, read, send with delivery-result check; send to contact name)
- [x] Location (platform LocationManager, reverse geocode)
- [x] Files (all-files access, sandboxed root, protected Android/data|obb)
- [x] Per-tool allow/confirm/deny UI (done in step 2)
- [x] Stretch: call log, dial (always confirmed), contacts search
- [x] Data access screen + wizard step; restricted-settings hint for sideloaded installs
- [ ] Later: MMS, SAF folder grants (no all-files), notification history persistence

## Step 4: airi-server relay
- [x] Enrollment codes + device registration (Keystore EC P-256 key)
- [x] Tunnel protocol + signed-challenge auth, reconnect with backoff
- [x] `/d/{id}/mcp` forwarding with streaming, multiplexing, cancel, timeouts
- [x] 401 brute-force throttling per client IP
- [x] Phone: tunnel client proxies to local server (same auth/policy), Remote access screen
- [x] Container image, Caddy compose, deploy docs, CLI (enroll/devices/revoke)
- [ ] On-device + real-relay smoke test
- [ ] Follow-up: OAuth 2.1 (metadata, authorize, token, CIMD + DCR fallback) for claude.ai connectors
- [ ] Follow-up: per-agent grants approved on phone; device-bound tokens

## Location triggers
Approved 2027-01-02. Design: ARCHITECTURE.md section 9, setup: docs/TRIGGERS.md.
- [x] Limited token: chosen tools only, works for an hour after a trigger
- [x] Places with arrive/leave, cooldown and log; restored after reboot
- [x] Detection without Google Play services; Google geofencing as an opt-in
- [x] Start a Claude scheduled task from the phone
- [x] Automatic navigation: trip list, learned places, car Bluetooth, battery question (docs/NAVIGATION.md)
- [ ] On-device: opening Maps from the background and while locked, and how to keep its voice muted
- [ ] Prove the full loop: task starts, run reaches airi with the limited token
- [ ] On-device: real arrive/leave trips, battery drain, Samsung background limits

## Releases
- [x] Stable signing config, key setup script, tag-triggered release workflow
- [ ] Create the signing key and repo secrets (`android/scripts/setup-signing-key.sh`)
- [ ] First release: `v0.1.0-alpha.1`
