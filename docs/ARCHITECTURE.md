# airi Architecture

**airi** (AI Remote Interface) turns a stock Android phone into an MCP server that AI agents can use to operate the device.

Status: draft v0.1 (2026-12-21). Target protocol: MCP `2026-07-28`, with `2025-11-25` kept as a fallback for older clients.

---

## 1. Goals and non-goals

**Goals**
- Agents connect to an on-device MCP server and can see the screen, act on it, and use device data (notifications, SMS, location, files, and optionally calls).
- Two modes are chosen at setup:
  - **User mode**: the agent acts on the owner's own phone. Impact on the owner must be minimal, and the phone must be reachable over the internet on wifi or cellular.
  - **Agent mode**: a dedicated phone that the agent owns. Policies are looser and extra control layers are allowed.
- Stock Android with no root. Minimum SDK 30 (Android 11), so `AccessibilityService.takeScreenshot()` is available. Target the latest SDK.
- No dependency on third-party apps such as Tailscale or Termux. The only optional extra is the `airi-server` relay, which can be self-hosted.
- Agents should find it easy to use: a small number of well-described tools, compact observations, and stable element references.

**Non-goals for v1**
- Root or system-privileged features, such as a hidden virtual display or silent app installs.
- Distribution on Google Play. Play policy restricts using the Accessibility API and SMS permissions together, so the APK is sideloaded.
- Running an LLM on the device.

---

## 2. System overview

```
 ┌──────────────┐  Streamable HTTP (LAN)              ┌──────────────────────────┐
 │  MCP client  │────────────────────────────────────▶│  airi Android app        │
 │ (Claude etc) │                                     │                          │
 └──────┬───────┘                                     │  AiriService (FGS)       │
        │ HTTPS (public)                              │   ├─ MCP server (Ktor)   │
        ▼                                             │   ├─ Policy engine       │
 ┌──────────────┐   WSS tunnel (phone dials out)      │   ├─ Relay client        │
 │ airi-server  │◀────────────────────────────────────│   └─ Tool providers      │
 │  (relay)     │                                     │  AiriAccessibilityService│
 └──────────────┘                                     │  AiriNotificationListener│
                                                      └──────────────────────────┘
```

Components:

| Component | Role |
|---|---|
| `AiriService` | A foreground service of type `specialUse` (plus `location` while a location tool runs). It hosts the MCP server and the relay client, and shows a persistent notification. |
| MCP server | `io.modelcontextprotocol:kotlin-sdk-server` running on Ktor CIO. Exposes Streamable HTTP at `/mcp`. Binds to localhost by default; LAN binding is opt-in. |
| `AiriAccessibilityService` | Provides the UI tree, screenshots, gestures, text input and global actions. |
| `AiriNotificationListener` | A `NotificationListenerService` that reads, dismisses and replies to notifications. |
| Tool providers | SMS, location, files, telephony and device info. Each is a self-contained module that registers its tools. |
| Policy engine | Decides allow, confirm or deny per tool, with rate limits and an audit log. |
| Relay client | Holds the outbound WSS tunnel to `airi-server`. |
| `airi-server` | A Python (FastAPI) relay. Gives each device a public MCP URL, handles OAuth, and forwards requests over the tunnel. |

---

## 3. Control layers

The app uses whichever layer is available, in this order:

1. **Accessibility tree** (primary): structured, cheap and precise.
2. **Screenshot plus coordinates** (fallback): for WebViews, games, Canvas and Flutter apps with a poor accessibility tree. Screenshots are taken with `AccessibilityService.takeScreenshot()`, so there is no MediaProjection consent prompt. Secure windows (`FLAG_SECURE`) return an error.
3. **Intents and content providers**: launching apps, deep links, `ACTION_SEND`, `ACTION_VIEW` and similar. Data tools never drive the UI.
4. **Agent mode only, optional**: wireless ADB through the on-device ADB pairing flow, for `input`, `am` and `pm`. Deferred to v2.

### Observation format (`screen_read`)

The tree is pruned to nodes that are visible and that are interactive or carry text. Each node gets a short integer `ref` that stays valid until the next observation. Output is a compact indented text format, not JSON, to save tokens:

```
[app] com.google.android.apps.messaging  [activity] ConversationActivity  [epoch] 41
#3 EditText "Text message" focused editable
#4 Button "Send SMS" clickable
#7 TextView "Hey, are we still on for 6?"
```

Options: `include_screenshot` (a JPEG with a configurable maximum edge, 1024 px by default), `annotate` (draws ref numbers on the screenshot for vision models), and `filter` (text match).

Actions take `ref` together with `epoch`. If the screen has changed since that observation, the server rejects the action with `STALE_REF` and returns a new observation. This prevents taps landing on the wrong element.

---

## 4. MCP tool catalog (v1)

Names are `snake_case` and grouped by prefix. Every tool has annotations (`readOnlyHint`, `destructiveHint`) and an `outputSchema`.

### Screen and UI
| Tool | Notes |
|---|---|
| `screen_read` | Returns the UI tree and optionally a screenshot (see above). |
| `screen_screenshot` | Screenshot only, with optional annotation. |
| `ui_tap` | Takes `ref` or `x,y`; optional `long_press`. |
| `ui_type` | Takes text and a target `ref` (or the focused field). Uses `ACTION_SET_TEXT`, falling back to the clipboard and paste. Optional `submit`. |
| `ui_swipe` / `ui_scroll` | `ui_scroll` takes a direction and an optional `ref` container. |
| `ui_key` | `back`, `home`, `recents`, `notifications`, `quick_settings`, `lock`. |
| `ui_wait` | Waits until text, a ref or the app is idle, or a timeout expires. |
| `app_list` / `app_launch` | `app_launch` accepts a package or a fuzzy label. |
| `intent_send` | Sends an explicit or implicit intent. Restricted by policy. |

### Notifications
`notifications_list` (active, plus a 6-hour history of removed ones), `notification_open`, `notification_dismiss`, `notification_reply` (RemoteInput inline reply), `notification_action` (taps an action button by its label).

### SMS
`sms_threads`, `sms_read`, `sms_send` (`to` accepts a contact name when contacts access is on; ambiguous names are rejected). Reads go through the `Telephony` provider. Sends use `SmsManager`. airi does not become the default SMS app, so sent messages are written by the system or the carrier app.

### Location
`location_get`: current or last known location, accuracy, and an optional reverse geocode. Uses the platform `LocationManager` (the fused provider on Android 12+), so it doesn't depend on Play Services. Needs "Allow all the time", because agents call while airi is in the background.

### Files
`files_list`, `files_read` (returns text, an image, or base64, with a size cap), `files_write` (create, overwrite or append), `files_search`. v1 needs all-files access (`MANAGE_EXTERNAL_STORAGE`, opt-in). Paths are relative to `/sdcard`. Traversal outside the root, and into `Android/data` or `Android/obb`, is refused. Folders granted through SAF are deferred.

### Phone (stretch goal)
`call_log`, `contacts_search`, `contact_recent` (one person's recent texts and calls, and whether a call is in progress; lists what it couldn't check), and `call_dial` (risk `CRITICAL`, so it always asks the owner, in both modes).

### Device
`device_info`: battery, network, screen state, foreground app, mode and permission status. Agents call this first to learn which capabilities are available.

Tools whose permission has not been granted are left out of `tools/list` rather than failing at call time.

---

## 5. User mode: minimising impact on the owner

Stock Android does not allow agent UI actions on a hidden display, so actions in user mode share the owner's real screen. Mitigations:

- **Presence detection.** The owner counts as "active" when the screen is on and has been touched within N seconds (tracked through accessibility events). While the owner is active, UI-driving tools follow the policy: `hold` (wait up to a timeout), `confirm` (show a heads-up prompt) or `deny`. Read-only and data tools never touch the screen and always run.
- **Visibility.** While the agent is acting, the app shows an overlay pill (`TYPE_ACCESSIBILITY_OVERLAY`, so no extra permission is needed) and updates the foreground notification. A kill switch is available from both the notification and the Quick Settings tile.
- **State restore.** Where it can, the app returns to the previous foreground app after a UI task.
- **Battery.** The tunnel uses WebSocket pings at about 4.5 minutes, plus the foreground service. The app asks for an exemption from battery optimisation and suggests the OEM-specific steps.

## 6. Security model

**Threats:** a stolen agent token; a compromised relay; a malicious app on the same device; a hostile LAN; prompt injection through screen content that steers the agent into harmful actions.

**Controls**
1. **Pairing.** The app creates an Ed25519 device key pair on first run, stored in the Android Keystore. Pairing uses a QR code that contains the relay URL, the device ID and a one-time pairing secret.
2. **Two-layer auth.**
   - Agent to relay: OAuth 2.1 with PKCE, as the MCP authorization spec requires. The relay is the authorization server and the resource server's metadata points to it. Client ID Metadata Documents are preferred, with Dynamic Client Registration as a fallback. Simple clients can instead use static bearer tokens issued by the app.
   - Relay to device: every forwarded request carries a short-lived token bound to the device. The app verifies it against grants the user has approved on the phone. A compromised relay therefore cannot create new grants by itself.
3. **Grants are approved on the phone.** A new agent appears as a pending grant, and the owner approves it in the app and chooses its scopes (`screen:read`, `ui:act`, `sms:read`, `sms:send`, and so on). Grants can be revoked at any time.
4. **Policy engine.** Each tool, per grant, is set to `allow`, `confirm` or `deny`. Risk classes: READ, UI_ACTION, MODIFY (local, low impact, such as dismissing a notification), SENSITIVE, and CRITICAL. Defaults in user mode: reads are allowed; `call_dial`, `intent_send` and `files_write` require confirmation; `sms_send` doesn't, because granting SMS access is the consent, and its description tells agents to get approval in their own session; UI actions follow the presence rule. Defaults in agent mode: everything allowed except `call_dial`, which requires confirmation. Rate limits apply per tool.
5. **Sensitive-surface guard.** Optionally deny UI actions when the foreground package is on a blocklist (banking, password managers, Settings → Security, airi itself). Text from password fields is never returned.
6. **Transport.** WSS to the relay with TLS 1.3. The LAN mode listener is off by default; when on, it needs a bearer token and uses self-signed TLS with the certificate pinned at pairing.
7. **Audit log.** Each call's tool, grant, arguments hash, result status and time are stored on the device and shown in the app.
8. **Prompt injection.** Tool results label screen and notification content as untrusted data, and the confirmation prompts are the backstop.

## 7. airi-server relay

Implemented in step 4. Operator docs: [server/README.md](../server/README.md).

- **Stack:** Python 3.12+, FastAPI and Uvicorn, SQLite. Ships as a container, fronted by Caddy for automatic TLS.
- **Pairing:** the operator runs `airi-server enroll`, which prints a one-time code (valid 10 minutes) as `airi://enroll?relay=…&code=…`. The phone creates a non-exportable EC P-256 key in the Android Keystore. It then calls `POST /v1/devices/register {code, name, public_key}` and gets back `{device_id, mcp_url}`. The device id is 128-bit random.
- **Tunnel:** the phone connects to `wss://<host>/v1/tunnel`. The relay sends a 32-byte nonce, and the phone signs `nonce || device_id` with ECDSA-SHA256. After that, JSON frames (`req`, `res`, `data`, `end`, `error`, `cancel`) multiplex HTTP exchanges with base64 bodies. A new connection from a device replaces its old one. WebSocket pings run every 30 s. The phone reconnects with exponential backoff, from 1 s up to 60 s.
- **Agent endpoint:** `https://<host>/d/<device_id>/mcp`. The relay strips hop-by-hop headers, forwards the request, and streams the response back, so SSE works. If the device is offline it returns `503` with `Retry-After`. If the phone doesn't start answering within 120 s it returns `504` and sends `cancel` to the phone.
- **Phone side:** the tunnel client forwards each request to its own local server at `http://127.0.0.1:8765/mcp`. Relayed traffic therefore goes through exactly the same bearer check, policy engine, confirmations and audit log as local traffic. Only `/mcp` is reachable through the tunnel.
- **Trust model:** the relay is something you host yourself, and it terminates TLS. It never stores agent tokens, but a compromised relay could see them in transit. Rotating the token on the phone revokes every agent at once. The relay also throttles brute force: 20 `401`s from one client IP within 10 minutes means `429`s, and those requests never reach the phone.
- **Deferred:** OAuth 2.1 authorization server (needed for clients such as claude.ai custom connectors that can't send static headers), per-agent grants approved on the phone, and end-to-end encryption between agent and phone.

## 8. Repo layout

```
android/        Kotlin app (Gradle, single :app module for now)
server/         airi-server relay (Python, uv)
docs/           Architecture and design notes
.github/        CI
TODO.md         Progress tracker
```

## 9. Location triggers

The phone starts a Claude run when it arrives at or leaves a place. Setup steps: [TRIGGERS.md](TRIGGERS.md).

```
place crossed ─▶ airi (phone) ── HTTPS: name, arrived/left, time ──▶ Claude scheduled task
                     ▲                                                     │
                     └──────── airi-server relay ◀── MCP, limited token ───┘
```

- **The phone calls Claude directly.** The relay isn't involved in the wake-up and never learns about places. The URL is pinned to `api.anthropic.com`, and the task's token can only start that one task. Coordinates are stored encrypted and never sent.
- **Detection doesn't need Google Play services.** `PlaceWatcher` uses Android's `LocationManager` from the existing foreground service. It checks every 2 to 15 minutes depending on the distance to the nearest edge, and waits for the significant-motion sensor while the phone is still. A crossing needs two agreeing fixes. On phones with Google's services, Android's own location providers may be backed by them; airi doesn't control that.
- **Google geofencing is opt-in** and off by default. The library is in the APK, but `GooglePlaces.kt` is the only file that uses it. Before opt-in it only checks whether Play services is installed. If it's missing or fails, airi goes back to Android's own location.
- **Limited token.** Triggered runs use a second bearer token that exposes only the tools the owner picked (`device_info` by default). It can text or look up only the people the owner listed, and each text shows a notification. It works for an hour after a trigger starts a run, and otherwise gets `403`. The policy engine still applies, and the audit log marks these calls `trigger`.
- **No duplicate runs.** The endpoint has no idempotency key, so airi retries only if it never connected, or on `429` and `503`. A lost answer isn't retried. Each place also has a cooldown.

### Automatic navigation

When the owner drives off to a place they haven't been, or from one, the phone opens directions. Setup: [NAVIGATION.md](NAVIGATION.md).

```
calendar ─▶ Claude scheduled run ── trips_set: title, address, time ──▶ airi (phone)
                                                                          │ car connects, or driving speed
                                                                          ▼
                                                  known route: nothing │ new: open Maps │ unsure or low battery: ask
```

- **Claude plans, the phone decides.** Nothing waits for a cloud run at departure. `planDeparture` in `trips/Trips.kt` is a pure function with unit tests.
- **Driving** is noticed when the chosen Bluetooth device connects while the phone is at a stop. The backup is a fix more than 250 m away at 6 m/s or more.
- **Places** are learned as stops of 10 minutes or more, within 250 m of each other. They are encrypted on the phone, and no tool returns them.
- **Destinations.** A planned trip is used from about 45 minutes plus 1.5 times the drive before it starts, until 30 minutes after. With none, leaving a new place offers directions home, which always waits for a tap.
- **Planning token.** It opens only `trips_list` and `trips_set`, and only while navigation is on. The worst it can do is suggest a wrong destination. Calls are audited as `planner`.
- **Google is opt-in here too.** Turning this on sends destination addresses to the maps app and to Android's address lookup, which Google provides on most phones. Without Google Maps, any app that handles `geo:` shows the address instead.

## 10. Roadmap

1. **Spec and scaffold** (this doc, the repo skeleton, CI).
2. **Android core, LAN only:** foreground service, MCP server, accessibility tools, setup wizard, bearer auth, presence policy.
3. **Data tools:** notifications, SMS, location, files, then the phone tools (stretch); per-tool policy UI.
4. **Relay:** `airi-server`, tunnel client, OAuth, grant approval on the phone.

## 11. Open questions

- Should the relay also offer end-to-end encryption between agent and device? Standard MCP clients only speak HTTPS, so this would need a client-side shim. Deferred.
- Wireless ADB layer for agent mode: in scope for v2?
- How many tools are too many? The catalog may need to collapse into a few multiplexed tools for some clients.
