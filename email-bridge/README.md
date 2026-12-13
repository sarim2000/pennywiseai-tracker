# Email Bridge — Dockerized IMAP IDLE + ntfy Wake-up Server

Lightweight Python 3.12 + FastAPI + SQLite (`aioimaplib`) service that watches your email inbox 24×7 over TLS (`IMAP IDLE`), caches matching transaction emails locally, optionally sends a zero-PII wake-up ping via `ntfy`, and exposes an HTTPS pull API (`/v1/health`, `/v1/messages`, `/v1/messages/ack`) for the PennyWise Android app.

## Why Email Bridge?

- **Zero phone battery drain for IMAP IDLE:** Your server holds the persistent IMAP connection instead of your phone.
- **Privacy-first:** Fetches with `BODY.PEEK[]` (never marks emails read), filters by bank/sender keywords (`SENDER_FILTERS`), stores only a rolling SQLite cache (`/data/email-bridge.db`), and sends zero financial data in `ntfy` wake-up pings.
- **Easy deployment:** One `.env` file and Docker Compose with automatic Caddy HTTPS.

## Quick Start

### 1. Configure `.env`

```bash
cd email-bridge
cp .env.example .env
```

Edit `.env` and fill in:
- `IMAP_EMAIL` — your mailbox address (e.g. `you@gmail.com`)
- `IMAP_APP_PASSWORD` — your 16-character Gmail App Password (see [docs/email-bridge-setup.md](../docs/email-bridge-setup.md#step-1-get-your-email-app-password-gmail) for step-by-step instructions)
- `BRIDGE_AUTH_TOKEN` — a strong random secret (generate with `openssl rand -hex 24`)
- `BRIDGE_DOMAIN` — your domain pointing to the server (e.g. `email-bridge.example.com`)

Optional:
- Set `NTFY_TOPIC` (and `NTFY_SECRET`) to receive 1–5 second real-time wake-ups in PennyWise.
- Set `SENDER_FILTERS` (defaults to `hdfcbank`; add comma-separated domains/keywords or `*` for all inbox emails).

### 2. Run with Docker & Caddy (Automatic HTTPS)

1. Point a DNS `A`/`AAAA` record (e.g. `email-bridge.example.com`) to your VM and open TCP ports `80` and `443`.
2. Build and start both containers:
   ```bash
   docker compose --profile caddy up -d --build
   ```
3. Verify HTTPS and IMAP status:
   ```bash
   curl -fsS https://email-bridge.example.com/healthz
   curl -fsS -H "Authorization: Bearer YOUR_BRIDGE_AUTH_TOKEN" https://email-bridge.example.com/v1/health
   ```

*(For local-only testing without Caddy/TLS, run `docker compose up -d --build` and test on `http://127.0.0.1:8788/v1/health`.)*

## Environment Variables

| Variable | Default | Purpose |
|---|---|---|
| `IMAP_EMAIL` | *(required)* | Mailbox username / email address |
| `IMAP_APP_PASSWORD` | *(required)* | App Password or IMAP password |
| `BRIDGE_AUTH_TOKEN` | *(recommended)* | Bearer token required on `/v1/*` endpoints |
| `IMAP_HOST` | `imap.gmail.com` | IMAP server hostname |
| `IMAP_PORT` | `993` | IMAPS TLS port |
| `IMAP_FOLDER` | `INBOX` | Mailbox folder to watch |
| `SENDER_FILTERS` | `hdfcbank` | Comma-separated sender substrings (`*` = all senders) |
| `INITIAL_LOOKBACK_DAYS` | `7` | Days of recent mail fetched on first run |
| `IDLE_RENEW_SECONDS` | `1080` | RFC 2177 `IDLE` renewal interval (18 min) |
| `MESSAGE_RETENTION_DAYS` | `7` | Auto-prune cached messages older than N days |
| `DELETE_ON_ACK` | `false` | Set `true` to delete messages immediately on `/v1/messages/ack` |
| `NTFY_TOPIC` | *(empty)* | `ntfy` topic to ping when new matching mail arrives |
| `NTFY_SERVER_URL` | `https://ntfy.sh` | `ntfy` server base URL |
| `NTFY_SECRET` | *(empty)* | Shared verification secret included in wake-up message body |
| `NTFY_ACCESS_TOKEN` | *(empty)* | Optional Bearer token for private/protected `ntfy` servers |
| `BRIDGE_DOMAIN` | `email-bridge.example.com` | Domain used by Caddy when `--profile caddy` is active |
| `BRIDGE_BIND_ADDR` | `127.0.0.1:8788` | Host port mapping for `email-bridge` |
| `DB_PATH` | `/data/email-bridge.db` | SQLite database file path |
| `LOG_LEVEL` | `INFO` | Python logging level (`INFO`, `DEBUG`, `WARNING`) |

## HTTP API

| Endpoint | Auth | Purpose |
|---|---|---|
| `GET /healthz` | None | Liveness probe for Docker / Caddy |
| `GET /v1/health` | Bearer | Connection test used by PennyWise (`Test Bridge`) |
| `GET /v1/messages?since=<cursor>` | Bearer | Incremental pull of cached emails |
| `GET /v1/messages?sinceMillis=<ms>` | Bearer | Time-windowed fetch for PennyWise `Rescan` |
| `POST /v1/messages/ack` | Bearer | Body `{"upToCursor": "..."}` — marks delivered messages |

## Local Development & Tests

```bash
cd email-bridge
python -m venv .venv
source .venv/bin/activate   # or .venv\Scripts\Activate.ps1 on Windows
pip install -r requirements.txt -r requirements-dev.txt
pytest
```
