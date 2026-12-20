# Email Bridge

A small Python 3.12 + FastAPI + SQLite service (`aioimaplib`) that keeps an `IMAP IDLE` connection open over TLS on your server, caches matching bank emails locally, sends an optional wake-up ping via `ntfy` with no personal data, and serves an HTTPS pull API (`/v1/health`, `/v1/messages`, `/v1/messages/ack`) for Autocent.

Your server holds the IMAP connection instead of your phone, so background battery drain stays near zero. Emails are read with `BODY.PEEK[]` (never marked read), filtered by `SENDER_FILTERS`, kept in a rolling SQLite cache (`/data/email-bridge.db`), and `ntfy` pings carry no amounts, merchants, or account numbers.

## Quick start

### 1. Configure `.env`

```bash
cd email-bridge
cp .env.example .env
```

Fill in:
- `IMAP_EMAIL`: your mailbox address, such as `you@gmail.com`
- `IMAP_APP_PASSWORD`: a 16-character Gmail App Password (see [docs/email-bridge-setup.md](../docs/email-bridge-setup.md#step-1-get-your-email-app-password-gmail))
- `BRIDGE_AUTH_TOKEN`: a random secret from `openssl rand -hex 24`
- `BRIDGE_DOMAIN`: the domain pointing to your server, such as `email-bridge.example.com`

Optional settings:
- Set `NTFY_TOPIC` and `NTFY_SECRET` for 1 to 5 second wake-ups in Autocent.
- Set `SENDER_FILTERS` (defaults to `hdfcbank`). Add comma-separated domains or keywords, or `*` for all mail.

### 2. Run with Docker and Caddy

1. Point a DNS `A` or `AAAA` record for your domain to your VM and open TCP ports `80` and `443`.
2. Start both containers:
   ```bash
   docker compose --profile caddy up -d --build
   ```
3. Check HTTPS and IMAP status:
   ```bash
   curl -fsS https://email-bridge.example.com/healthz
   curl -fsS -H "Authorization: Bearer YOUR_BRIDGE_AUTH_TOKEN" https://email-bridge.example.com/v1/health
   ```

For local testing without Caddy or TLS, run `docker compose up -d --build` and call `http://127.0.0.1:8788/v1/health`.

## Environment variables

| Variable | Default | Purpose |
| --- | --- | --- |
| `IMAP_EMAIL` | required | Mailbox username or email address |
| `IMAP_APP_PASSWORD` | required | App Password or IMAP password |
| `BRIDGE_AUTH_TOKEN` | recommended | Bearer token required on `/v1/*` endpoints |
| `IMAP_HOST` | `imap.gmail.com` | IMAP server hostname |
| `IMAP_PORT` | `993` | IMAPS TLS port |
| `IMAP_FOLDER` | `INBOX` | Mailbox folder to watch |
| `SENDER_FILTERS` | `hdfcbank` | Comma-separated sender substrings (`*` for all senders) |
| `INITIAL_LOOKBACK_DAYS` | `7` | Days of recent mail fetched on first run |
| `IDLE_RENEW_SECONDS` | `1080` | RFC 2177 `IDLE` renewal interval (18 min) |
| `MESSAGE_RETENTION_DAYS` | `7` | Auto-prune cached messages older than N days |
| `DELETE_ON_ACK` | `false` | Set `true` to delete messages immediately on `/v1/messages/ack` |
| `NTFY_TOPIC` | empty | `ntfy` topic to ping when matching mail arrives |
| `NTFY_SERVER_URL` | `https://ntfy.sh` | `ntfy` server base URL |
| `NTFY_SECRET` | empty | Shared secret sent in the wake-up body |
| `NTFY_ACCESS_TOKEN` | empty | Optional Bearer token for private `ntfy` servers |
| `BRIDGE_DOMAIN` | `email-bridge.example.com` | Domain used by Caddy with `--profile caddy` |
| `BRIDGE_BIND_ADDR` | `127.0.0.1:8788` | Host port mapping for `email-bridge` |
| `DB_PATH` | `/data/email-bridge.db` | SQLite database file path |
| `LOG_LEVEL` | `INFO` | Python logging level (`INFO`, `DEBUG`, `WARNING`) |

## HTTP API

| Endpoint | Auth | Purpose |
| --- | --- | --- |
| `GET /healthz` | None | Liveness probe for Docker and Caddy |
| `GET /v1/health` | Bearer | Connection check used by Autocent (`Test Bridge`) |
| `GET /v1/messages?since=<cursor>` | Bearer | Incremental pull of cached emails |
| `GET /v1/messages?sinceMillis=<ms>` | Bearer | Time-windowed fetch for Autocent `Rescan` |
| `POST /v1/messages/ack` | Bearer | Body `{"upToCursor": "..."}` marks delivered messages |

## Local development and tests

```bash
cd email-bridge
python -m venv .venv
source .venv/bin/activate   # or .venv\Scripts\Activate.ps1 on Windows
pip install -r requirements.txt -r requirements-dev.txt
pytest
```
