# airi-server

Self-hostable relay that gives each paired airi phone a public MCP URL. The phone dials out over WSS, so it works on wifi or cellular with no port forwarding and no VPN app. Design: [../docs/ARCHITECTURE.md](../docs/ARCHITECTURE.md#7-airi-server-relay).

## How it works

- The phone registers once with a one-time **enrollment code** and an EC P-256 public key. The private key is held in the phone's Android Keystore and never leaves the device.
- The phone keeps a WebSocket open to `/v1/tunnel`. Each time it connects, it signs a fresh challenge to prove its identity.
- Agents call `https://<your-domain>/d/<device_id>/mcp`. The relay forwards each request through the tunnel unchanged and streams the response back.
- **The phone stays the authority.** The relay doesn't hold or check agent tokens. The phone's bearer-token check and its policy engine (confirmations, presence hold, pause) apply exactly as they do on the LAN.
- If a client IP gets 20 authentication failures within 10 minutes, it receives `429` and its requests no longer reach the phone.

## Deploy (Docker + Caddy, automatic HTTPS)

```bash
git clone https://github.com/jduncan8142/airi && cd airi/server
echo "AIRI_DOMAIN=relay.example.com" > .env      # DNS must already point here; ports 80/443 open
docker compose up -d
docker compose exec relay airi-server enroll     # prints a one-time pairing string
```

On the phone, open airi, tap **Remote access**, paste the `airi://enroll?...` string, and tap Connect. The pairing screen then shows the public MCP URL and the `claude mcp add` command.

Other commands:

```bash
docker compose exec relay airi-server devices          # list paired phones and their URLs
docker compose exec relay airi-server revoke <id>      # unpair a phone
```

## Behind Nginx Proxy Manager (or another existing proxy)

```bash
git clone https://github.com/jduncan8142/airi && cd airi/server
echo "AIRI_DOMAIN=airi.example.com" > .env       # hostname NPM will serve
docker compose -f docker-compose.npm.yml up -d    # relay on host port 8080 (AIRI_PORT to change)
curl -s localhost:8080/healthz                    # {"ok":true,...}
```

In NPM, add a **Proxy Host**:

- **Details:** Domain `airi.example.com`, scheme `http`, forward to this host's LAN IP and port `8080`, **Websockets Support on**. Block Common Exploits can stay on. Leave Cache Assets off.
- **SSL:** request a Let's Encrypt certificate, then turn on Force SSL and HTTP/2.
- **Advanced:** paste the following, so MCP responses stream and on-phone approvals don't time out:

```nginx
proxy_buffering off;
proxy_request_buffering off;
proxy_read_timeout 300s;
proxy_send_timeout 300s;
client_max_body_size 10m;
```

Check it from outside: `curl https://airi.example.com/healthz`. Then enroll with `docker compose -f docker-compose.npm.yml exec relay airi-server enroll`.

If NPM runs in Docker on the same host, you can skip the port mapping: join the relay to NPM's network and forward to `relay:8080` instead.

Any other host that can terminate TLS and proxy WebSockets works in place of Caddy (nginx, Traefik, Cloudflare Tunnel). Disable response buffering for `/d/*/mcp`.

## Configuration

| Variable | Default | Meaning |
|---|---|---|
| `AIRI_PUBLIC_URL` | `http://localhost:8080` | Base URL that agents use. It's put into the MCP URLs the relay hands out. |
| `AIRI_DB` | `airi-server.db` (`/data/...` in Docker) | SQLite file. |
| `AIRI_RESPONSE_TIMEOUT` | `120` | Seconds to wait for the phone to start answering. This covers on-phone approvals. |
| `AIRI_TRUST_PROXY` | `1` | Use the last `X-Forwarded-For` entry (added by your proxy) as the client IP for rate limiting. Set it to `0` if the relay is exposed without a proxy in front. |
| `AIRI_PORT` | `8080` | Host port in `docker-compose.npm.yml`. |

## Development

```bash
uv sync
uv run pytest
uv run airi-server serve --port 8080
```
