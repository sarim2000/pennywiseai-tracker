# Autocent relay

Standalone Node.js + Hono + `ws` + SQLite (`node:sqlite`) or PostgreSQL (`DATABASE_URL`) relay that lets Claude, ChatGPT, and other MCP apps — and the big-screen dashboard at `/dashboard/` — ask a user's phone about their Autocent data (ADR 0002). It passes tool calls to the phone over the phone's WebSocket and stores or logs no money data. What it stores: a random ID per phone, a hash of the phone's secret, short-lived pairing codes, and OAuth grants (hashed tokens, the AI app's name).

- `npm test` — builds the dashboard, then runs end-to-end tests with a fake phone (OAuth, pairing, WebSocket tool calls, refresh rotation, CIMD/SSRF checks, revoke, dashboard headers).
- `npm run build` — builds the dashboard into `public/dashboard/` and compiles TypeScript into `dist/`.
- `npm start` — runs the compiled production server (`node dist/server.js`).
- Local run: `npm run build && BASE_URL=http://localhost:8787 npm start`, then `node scripts/fake-phone.mjs http://localhost:8787` for sample data and a pairing code.

## Self-hosting on a VM with Docker

Anyone can run their own cloud-independent relay on any Linux VM with Docker. No Cloudflare account is required.

### Option 1: Docker Compose + Caddy (automatic HTTPS)

1. Point a DNS `A`/`AAAA` record (for example `relay.example.com`) at your VM and open TCP ports `80` and `443`.
2. Copy `relay/` onto the VM, then configure `.env`:
   ```bash
   cd relay
   cp .env.example .env
   # Edit .env and set:
   # RELAY_DOMAIN=relay.example.com
   # BASE_URL=https://relay.example.com
   ```
3. Build and start the relay + Caddy reverse proxy:
   ```bash
   docker compose up -d --build
   ```
4. Verify it is healthy:
   ```bash
   docker compose ps
   curl -fsS https://relay.example.com/healthz
   ```

SQLite data is persisted in the `relay_data` Docker volume at `/data/relay.db`.

### Option 2: Standalone Docker image (behind your own Nginx/Traefik)

If your VM already runs a reverse proxy that terminates TLS and forwards `X-Forwarded-For` + WebSocket upgrades (`Upgrade` / `Connection`):

```bash
cd relay
docker build -t autocent-relay .
docker run -d \
  --name autocent-relay \
  --restart unless-stopped \
  -p 127.0.0.1:8787:8787 \
  -v autocent_relay_data:/data \
  -e BASE_URL=https://relay.example.com \
  -e TRUST_PROXY=true \
  autocent-relay
```

Then in Autocent: Settings → AI Features → Connect Claude / ChatGPT → **Custom relay server (Advanced)** (`Experts Only`), enter `https://relay.example.com`, and connect your AI apps again. They use `https://relay.example.com/mcp`; the dashboard is at `https://relay.example.com/dashboard/`.

## Environment variables

| Variable | Default | Purpose |
|---|---|---|
| `BASE_URL` | `http://localhost:8787` | Public `https://` origin (no trailing slash) used in OAuth metadata and `resource` checks |
| `PORT` | `8787` | HTTP/WebSocket listen port |
| `HOST` | `0.0.0.0` | Listen address |
| `DATABASE_URL` | *(unset)* | Optional PostgreSQL URI (`postgres://user:pass@host:5432/db`). When set, PostgreSQL is used instead of SQLite and `DB_PATH` is ignored |
| `DB_PATH` | `./data/relay.db` | SQLite database file path (`/data/relay.db` in Docker), used when `DATABASE_URL` is not set |
| `TRUST_PROXY` | `false` | Set `true` behind Caddy/Nginx so rate limits read the proxy-appended `X-Forwarded-For` IP |
| `BRAND_NAME` | `Autocent` | Overrides the brand name shown on relay pages and responses |

## Phone API

All but registration need `Authorization: Device <deviceId>.<secret>`.

| Route | Purpose |
|---|---|
| `POST /device` | Register a phone → `{deviceId, secret}` |
| `POST /device/pair` | New 6-digit pairing code, valid 5 minutes |
| `GET /device/connect` | WebSocket for an AI session. Receives `{type:"call",id,name,arguments}`, answers `{type:"result",id,result}`; `ping` → `pong` |
| `GET /device/connections` · `DELETE /device/connections/:id` | List or revoke AI connections |
| `DELETE /device` | Reset: revoke every connection and forget the phone |
