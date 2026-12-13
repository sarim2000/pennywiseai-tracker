# Real-Time Wake-up via `ntfy` — Concept & Setup Guide

**Real-Time Wake-up via `ntfy`** gives you **1–5 second transaction email syncing** with **~0% PennyWise battery drain** and **no persistent foreground notification**.

Instead of PennyWise keeping a 24×7 connection open to your inbox, the lightweight [`ntfy`](https://ntfy.sh/) Android app acts as a silent **"doorbell"**: when a new email arrives, a push ping wakes PennyWise for less than a second so it can pull the email and go right back to sleep.

---

## How This Syncing Approach Works

```mermaid
sequenceDiagram
    participant Mail as Bank Email / Inbox
    participant Bridge as Self-Hosted Email Bridge (or Custom Script)
    participant NtfySrv as ntfy Server (ntfy.sh or Self-Hosted)
    participant NtfyApp as ntfy Android App
    participant PW as PennyWise App

    Mail->>Bridge: New email arrives (IMAP IDLE)
    Bridge->>NtfySrv: POST tiny wake-up ping (no financial data)
    NtfySrv-->>NtfyApp: Push notification arrives on phone
    NtfyApp-->>PW: Local Android Broadcast / UnifiedPush Intent
    PW->>Bridge: Wakes for <1s & pulls new emails (HTTPS GET /v1/messages)
    Note over PW: Parses transaction, deduplicates with SMS, sleeps
```

### Two Key Things to Understand
1. **`ntfy` is only the wake-up doorbell — not your email source:**
   - The `ntfy` notification itself does **not** carry your bank email or transaction details.
   - When `ntfy` wakes PennyWise up, PennyWise immediately runs a quick background sync (`EmailSyncWorker`) and pulls emails from:
     - Your **Email Bridge URL** (if configured under the `ntfy` card or the Email Bridge card — **recommended**), **or**
     - Your connected **Google OAuth (Gmail API)** or **IMAP** account (if no Email Bridge URL is set).
2. **You need a push source to ring the doorbell:**
   - The easiest push source is PennyWise's own **[Self-Hosted Email Bridge](email-bridge-setup.md)** (`email-bridge/`), which has built-in `ntfy` wake-up support via `.env`.
   - Alternatively, power users can use any mail rule, IMAP script, or automation (e.g., n8n / Home Assistant / Sieve) that sends an HTTP `POST` to your `ntfy` topic whenever a bank email arrives.

---

## Step 1: Install & Configure the `ntfy` Android App

1. Install **`ntfy`** on your Android phone from [F-Droid](https://f-droid.org/packages/io.heckel.ntfy/) or [Google Play](https://play.google.com/store/apps/details?id=io.heckel.ntfy).
2. **Important for instant wake-ups:** Exempt `ntfy` from Android battery optimization (*Phone Settings → Apps → ntfy → Battery → Unrestricted*), and if you use F-Droid's build without Google FCM, enable **Use Instant Delivery** (WebSocket) inside `ntfy` Settings.
3. Choose a **private, hard-to-guess topic name** — anyone who knows a topic name on public `ntfy.sh` can publish to it! Generate a random topic name like:
   ```text
   pennywise-mail-8f3a91c4e2b0
   ```
   *(Or point the `ntfy` app to your own self-hosted `ntfy` server.)*
4. Open the `ntfy` app → tap **`+`** → subscribe to your topic name.
5. **Enable Local Broadcasts (Required!):**
   - In the `ntfy` app, open **Settings → Advanced / Broadcasts** and turn **ON** **"Broadcast received messages"** *(this emits `io.heckel.ntfy.MESSAGE_RECEIVED` locally on your phone when a push arrives)*.
   - *(Optional)* You can also mute/minimize notification sound for that topic inside `ntfy` so wake-up pings stay silent while still waking PennyWise.

> [!NOTE]
> **UnifiedPush users:** PennyWise's `EmailPushReceiver` also listens for `org.unifiedpush.android.connector.MESSAGE` if you route wake-ups through UnifiedPush.

---

## Step 2: Configure PennyWise

1. Open PennyWise → **Settings → SMS & Email Tracking → Email Sync**.
2. Under **Sync & Real-Time Delivery**, select **Real-Time Wake-up via ntfy**.
3. Fill in:
   - **ntfy Topic filter (optional, recommended):** Enter your exact topic name (e.g., `pennywise-mail-8f3a91c4e2b0`). This ensures unrelated `ntfy` notifications on your phone never wake PennyWise.
   - **Shared verification secret (optional, strongly recommended):** Enter a random secret phrase (e.g. generated with `openssl rand -hex 12`). PennyWise will only trigger a sync if the incoming `ntfy` message text contains this secret — protecting you even if someone guesses your topic on `ntfy.sh`. *(Stored encrypted in Android Keystore; never retrievable.)*
4. Tap **Save ntfy Settings**.
5. *(Recommended if using Email Bridge)* Scroll inside the `ntfy` card to **Optional Email Bridge Pull URL**, enter your **Email Bridge Base URL** and **Email Bridge Bearer Token**, and tap **Save Bridge Settings**.
   - If you leave this blank, PennyWise will pull from whichever account mode you connected at the top (**Google OAuth** or **IMAP + App Password**).

---

## Step 3: Connect Your Push Source

### Option A: Using Self-Hosted Email Bridge (Recommended)

In your `email-bridge/.env` file, add your `ntfy` topic and matching verification secret:

```env
NTFY_TOPIC=pennywise-mail-8f3a91c4e2b0
NTFY_SERVER_URL=https://ntfy.sh
NTFY_SECRET=your-matching-verification-secret
# Only needed if your ntfy server requires authentication:
NTFY_ACCESS_TOKEN=
```

Restart the container to apply:

```bash
cd email-bridge
docker compose up -d
```

Whenever a new bank email arrives, `email-bridge` caches it in SQLite and sends a minimal `"pennywise-wake <NTFY_SECRET>"` ping to `ntfy` — **zero financial details ever touch the `ntfy` server**.

### Option B: Custom Webhook / Script (Without Email Bridge)

If you use Google OAuth or IMAP directly on PennyWise and trigger wake-ups from another tool (such as Gmail Apps Script, Sieve, or Home Assistant), send a `POST` request to your topic containing your verification secret:

```bash
curl -X POST "https://ntfy.sh/pennywise-mail-8f3a91c4e2b0" \
  -H "Title: PennyWise Sync" \
  -d "pennywise-wake your-matching-verification-secret"
```

---

## Step 4: Test End-to-End

Send a manual test ping from any terminal:

```bash
curl -d "pennywise-wake your-matching-verification-secret" \
  https://ntfy.sh/pennywise-mail-8f3a91c4e2b0
```

Within 1–5 seconds:
1. Your `ntfy` Android app receives the message.
2. `ntfy` broadcasts `io.heckel.ntfy.MESSAGE_RECEIVED` to PennyWise.
3. Open **Settings → SMS & Email Tracking → Email Sync** and check **Last sync** — the timestamp will update to just now!

---

## Troubleshooting

| Symptom | Fix |
|---|---|
| `ntfy` receives the notification, but PennyWise doesn't sync | Open the `ntfy` app → **Settings** and verify **"Broadcast received messages"** is turned **ON**. |
| Still not syncing after enabling broadcasts | Check that **Email Tracking** is enabled, **Real-Time Wake-up via ntfy** is selected, **ntfy Topic filter** matches your topic spelling, and the **Shared verification secret** matches what the sender sends. |
| Wake-ups are delayed by several minutes when screen is off | Exempt the **`ntfy`** app (not necessarily PennyWise) from battery optimization, and on F-Droid `ntfy` builds ensure **Instant Delivery** is enabled. |
| `Last sync` updates, but `0 new` and no error | Your push worked! If using Email Bridge, verify `SENDER_FILTERS` in `email-bridge/.env` matches your bank's sender domain. If using OAuth/IMAP directly, check `Sync Now` to confirm inbox access. |
