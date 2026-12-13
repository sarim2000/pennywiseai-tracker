# Self-Hosted Email Bridge — Concept & Setup Guide

The **Self-Hosted Email Bridge** lets your own always-on server (for example a free-tier cloud VM) watch your email inbox 24×7 over `IMAP IDLE` and serve new bank transaction emails to PennyWise over a lightweight HTTPS API — without keeping a battery-draining IMAP socket open on your phone.

> **Not to be confused with the AI Access Relay (`relay/`):**
> PennyWise uses **Relay** exclusively for the optional MCP connection to Claude/ChatGPT. **Email Bridge** (`email-bridge/`) is solely for syncing bank transaction emails into PennyWise on your phone.

---

## How This Syncing Approach Works

```mermaid
flowchart LR
    Bank["Bank / Card Alert Email"] --> Mailbox["Your Email Provider (Gmail / IMAP)"]
    Mailbox <-->|"24x7 IMAPS IDLE (Read-only BODY.PEEK)"| Bridge["Self-Hosted Email Bridge (Docker + Caddy HTTPS)"]
    Bridge -->|"Caches matching alerts in SQLite"| DB[("email-bridge.db")]
    Bridge -->|"Optional zero-PII wake-up ping"| Ntfy["ntfy (1-5s Push)"]
    Ntfy -->|"Wakes PennyWise for <1s"| App["PennyWise Android App"]
    App -->|"HTTPS GET /v1/messages + Bearer Token"| Bridge
```

### What Happens Step by Step
1. **24×7 Inbox Watching on Your Server:** The `email-bridge` Docker container holds a single encrypted TLS (`IMAPS`) connection to your mailbox using `IMAP IDLE`.
2. **Read-Only & Privacy-Filtered:** It fetches messages using `BODY.PEEK[]` so emails are **never marked as read**. By default (`SENDER_FILTERS`), it caches only matching bank alert emails (not personal emails) in a local SQLite database with automatic expiry (`MESSAGE_RETENTION_DAYS=7`).
3. **Battery-Friendly Pull on Your Phone:**
   - **With Polling + App Open:** PennyWise checks your Email Bridge on your chosen schedule (`15m`–`6h`) and whenever you open the app.
   - **Paired with `ntfy` (Recommended for Instant Delivery):** As soon as Email Bridge caches a new email, it sends a tiny zero-PII wake-up ping to `ntfy`. Your phone wakes PennyWise for less than a second to pull the new email immediately — giving you **1–5 second delivery with ~0% battery drain**.

---

## Prerequisites

1. **A Linux VM / server with Docker & Docker Compose** (e.g., Oracle Cloud Always-Free VM, Hetzner, DigitalOcean, etc.) and a domain/subdomain pointing to its IP (with TCP ports `80` and `443` open for automatic HTTPS via Caddy).
2. **An IMAP-enabled email account & App Password** (step-by-step instructions below).

---

## Step 1: Get Your Email App Password (Gmail)

Google hides the App Passwords option from the main Security menu in newer account layouts, so follow these exact steps:

### 1.1 Enable 2-Step Verification (Required)
App Passwords will **not** appear unless 2-Step Verification is turned on:
1. Open [myaccount.google.com/security](https://myaccount.google.com/security).
2. Under **How you sign in to Google**, click **2-Step Verification** and turn it **ON** if it isn't already.

> [!NOTE]
> If you use a work/school **Google Workspace** account and don't see App Passwords, your Workspace administrator may have disabled App Passwords or enforced Google Advanced Protection.

### 1.2 Open the App Passwords Page
Because Google removed App Passwords from the top-level Security menu, use any of these three ways:
- **Fastest (Direct Link):** Open **[myaccount.google.com/apppasswords](https://myaccount.google.com/apppasswords)** while signed into your Gmail account.
- **Via Search Bar:** Go to [myaccount.google.com](https://myaccount.google.com), click the **Search Google Account** bar at the top, type **`App passwords`**, and select **App passwords (Security)**.
- **Via Menus:** Go to **Security → 2-Step Verification** (re-enter your password if asked), then scroll all the way down to the bottom of the page and click **App passwords**.

### 1.3 Create & Copy the App Password
1. In the **App name** box, type a label you'll recognize (for example, `PennyWise Email Bridge`) and click **Create**.
2. Google will show a **16-character password** (4 groups of 4 letters, like `abcd efgh ijkl mnop`).
3. **Copy it immediately** — once you close the popup, Google will never show it again. *(You can paste it into `.env` with or without spaces.)*

### 1.4 Verify IMAP Is Enabled in Gmail
1. Open [Gmail](https://mail.google.com) on the web.
2. Click the **Settings gear icon** (top right) → **See all settings**.
3. Go to the **Forwarding and POP/IMAP** tab.
4. Under **IMAP access**, ensure **Enable IMAP** is selected, then click **Save Changes** at the bottom.

*(For non-Gmail providers like Fastmail, iCloud, or custom IMAP, use your provider's IMAP host, TLS port `993`, and an app-specific password.)*

---

## Step 2: Download & Configure `email-bridge`

On your server, clone the repository (or copy the `email-bridge/` folder):

```bash
git clone https://github.com/paresh996/pennywiseai-tracker.git
cd pennywiseai-tracker/email-bridge
cp .env.example .env
```

Generate a strong random bearer token that PennyWise will use to authenticate with your Email Bridge:

```bash
openssl rand -hex 24
```

Edit `.env` and fill in your values:

```env
# Required: Your Gmail / IMAP credentials
IMAP_EMAIL=you@gmail.com
IMAP_APP_PASSWORD=xxxx-xxxx-xxxx-xxxx

# Required: Paste the random token generated above
BRIDGE_AUTH_TOKEN=your-generated-random-token

# Required for Caddy HTTPS: Your domain pointing to this VM
BRIDGE_DOMAIN=email-bridge.example.com

# Optional: Comma-separated sender keywords to cache (or * for all emails)
SENDER_FILTERS=hdfcbank

# Optional: Auto-delete cached messages after N days
MESSAGE_RETENTION_DAYS=7
```

> [!TIP]
> **Want 1–5 second instant wake-ups too?**
> Also set `NTFY_TOPIC` and `NTFY_SECRET` in `.env` right now, then follow the [Real-Time Wake-up via ntfy guide](email-ntfy-setup.md).

---

## Step 3: Start Email Bridge with Docker & Caddy (Automatic HTTPS)

1. Point a DNS **`A` / `AAAA`** record (for example `email-bridge.example.com`) at your VM's public IP.
2. Open TCP ports **`80`** and **`443`** in your cloud firewall / security list (and `ufw` / `iptables` on the VM).
3. Build and start both `email-bridge` and `caddy`:
   ```bash
   docker compose --profile caddy up -d --build
   ```
4. Check logs to confirm IMAP connected cleanly:
   ```bash
   docker compose logs -f email-bridge
   ```
5. Verify HTTPS and authentication:
   ```bash
   curl -fsS https://email-bridge.example.com/healthz
   curl -fsS -H "Authorization: Bearer YOUR_BRIDGE_AUTH_TOKEN" \
     https://email-bridge.example.com/v1/health
   ```
   You should see `"imapConnected": true` in `/v1/health`.

---

## Step 4: Connect Email Bridge in PennyWise

1. Open PennyWise on your phone → **Settings → SMS & Email Tracking → Email Sync**.
2. Under **Sync & Real-Time Delivery**, select **Self-Hosted Email Bridge**.
3. Enter:
   - **Email Bridge Base URL (HTTPS):** `https://email-bridge.example.com`
   - **Email Bridge Bearer Token:** the `BRIDGE_AUTH_TOKEN` from your `.env` (stored encrypted in Android Keystore AES-256-GCM; never viewable again or exported in backups)
4. Tap **Test Bridge** — you should see `Email Bridge reachable: {"status":"ok",...,"imapConnected":true,...}`.
5. Tap **Save Bridge Settings**.
6. Choose your fallback **Background polling interval** (e.g. `30m` or `1h`) and keep **Instant sync when opening PennyWise** enabled.
7. Tap **Sync Now** at the bottom to test fetching cached emails immediately.

> [!NOTE]
> When **Self-Hosted Email Bridge** (or **Real-Time Wake-up via ntfy** with an Email Bridge URL configured) is active, PennyWise fetches emails from your Email Bridge instead of connecting directly to Gmail OAuth or IMAP from your phone. You don't need to sign into Google OAuth or IMAP inside the app unless you want Google Drive backups.

---

## Security & Privacy Model

- **End-to-end control:** Your server runs open-source code (`email-bridge/`). No PennyWise cloud service ever sees your emails.
- **Encrypted credentials:** Your `BRIDGE_AUTH_TOKEN` on the phone is sealed with Android Keystore AES-256-GCM and excluded from backups.
- **Minimal retention:** Cached emails are pruned automatically after `MESSAGE_RETENTION_DAYS` (default `7` days). Set `DELETE_ON_ACK=true` in `.env` if you want messages deleted immediately as soon as PennyWise acknowledges receipt.
- **HTTPS enforcement:** PennyWise requires `https://` for any public domain.

---

## Troubleshooting

| Symptom | Fix |
|---|---|
| `Test Bridge` fails with connection timeout | Check that your VM firewall / security group allows TCP `80` and `443`, and `docker compose ps` shows both `email-bridge` and `caddy` running. |
| `Email Bridge health check failed (401)` | `BRIDGE_AUTH_TOKEN` in `.env` does not match the Bearer token entered in PennyWise. Re-enter and tap **Save Bridge Settings**. |
| `imapConnected: false` in `/v1/health` | Check `docker compose logs -f email-bridge`. Usually caused by an incorrect Gmail App Password, 2-Step Verification being off, or IMAP not enabled in Gmail settings. |
| Expected emails aren't showing up | Check `SENDER_FILTERS` in `.env`. Add your bank's domain comma-separated (e.g., `hdfcbank,icicibank`) or set `SENDER_FILTERS=*`, then run `docker compose --profile caddy up -d`. |
