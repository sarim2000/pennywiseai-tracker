# Email Transaction Sync — Architecture & Implementation Spec

> **Status:** Finalized design specification (pre-implementation).  
> **Scope:** Unified Google account / email access (OAuth 2.0 + IMAP App Password), real-time & polling sync modes, and architecture boundaries for future email parsing & SMS deduplication.

---

## 1. Goals & Constraints

1. **Capture transactions delivered only via email** (where no bank SMS is sent), while cleanly deduplicating transactions that arrive via **both** SMS/notification and email.
2. **Preserve existing Google OAuth 2.0 PKCE support** (currently used for Google Drive backups in `GoogleDriveOAuthManager`), extending it to also support Gmail access when OAuth is active.
3. **Add an optional IMAP + App Password mode** for users who prefer not to use Google OAuth or want to connect non-Gmail IMAP providers.
4. **Mutually exclusive active connection mode:** Only **one** authentication mode (**Google OAuth** *or* **IMAP + App Password**) can be active at a time.
5. **Non-retrievable secrets:** The IMAP App Password (and any Email Bridge bearer secret) must be encrypted at rest via Android Keystore and **must never be retrievable, viewable, or exported** back to the user.
6. **Multiple delivery/sync strategies:** Support zero-dependency polling + instant sync, self-hosted Email Bridge, `ntfy` real-time wake-up, and direct `IMAP IDLE`, with concise **Pros & Cons** shown directly in the UI for each option.

---

## 2. Authentication Modes (Mutually Exclusive)

Only one mode is active at any time. Switching from OAuth to IMAP (or vice versa) disconnects and clears the active credentials of the previous mode after user confirmation.

### Mode A: Google OAuth 2.0 (PKCE) — Drive + Gmail

Extends the existing browser PKCE flow (`GoogleDriveOAuthManager`, `MainActivity.handleOAuthIntent`, `${applicationId}:/oauth2redirect`).

- **Scopes requested:**
  - `https://www.googleapis.com/auth/drive.file` (existing Google Drive backup access)
  - `https://www.googleapis.com/auth/gmail.readonly` (read-only Gmail REST API access)
- **Capabilities enabled:**
  - Google Drive Backups (`GoogleDriveApiClient`)
  - Gmail API Mail Access (`GET /gmail/v1/users/me/profile`, `messages`, `history`)
- **Token lifecycle:**
  - Standard OAuth2 `access_token` + `refresh_token` stored in DataStore; `getValidAccessToken()` refreshes expired access tokens automatically before API calls.
  - **Personal / Unverified "In production" note:** Publishing the Google Cloud OAuth consent screen to **"In production"** without submitting for restricted-scope verification allows personal use (up to the 100-user unverified cap) without the 7-day Testing-mode refresh token expiration.
- **Manual Google Cloud Console steps required:**
  1. Enable **Gmail API** in **APIs & Services → Library** in the same project as `GOOGLE_DRIVE_CLIENT_ID`.
  2. Add `https://www.googleapis.com/auth/gmail.readonly` under **OAuth consent screen → Data Access / Scopes**.
  3. Set OAuth publishing status to **In production** (if avoiding 7-day Testing token expiry; personal use shows the unverified-app bypass warning once during consent).
  4. Verify Android OAuth Client ID(s) cover both release (`com.pennywiseai.tracker`) and debug (`com.pennywiseai.tracker.debug`) package names + signing SHA-1s with Custom URI scheme enabled (or use the in-app **Custom Client ID** override).

### Mode B: IMAP + App Password — Mail Only

Zero-OAuth, zero-Google-Cloud alternative using standard IMAP over TLS.

- **Configuration fields:**
  - **Email / Username** (e.g. `user@gmail.com`)
  - **App Password** (e.g. 16-character Google App Password)
  - **Advanced (collapsible, pre-filled defaults):**
    - **IMAP Host:** default `imap.gmail.com` (editable for any IMAP provider)
    - **IMAP Port:** default `993` (TLS/SSL, editable)
- **Capabilities enabled:**
  - Direct IMAP Mail Access (`IMAPS` over `SSLSocketFactory`)
  - **Google Drive Backup boundary:** Google Drive REST API v3 strictly requires OAuth 2.0 Bearer tokens and **cannot** authenticate using an IMAP App Password. When IMAP mode is active, Google Drive backup is disabled with a clear note explaining that Drive requires OAuth mode (local/folder/Beancount backups continue to work normally).
- **Security & Write-Only Password Handling:**
  - Before saving, test the login (`LOGIN` / `CAPABILITY` over TLS) so typos fail immediately.
  - Seal the App Password using **Android Keystore AES-256-GCM** (dedicated Keystore alias, following the `DeviceSecretBox` pattern).
  - Store only the sealed ciphertext in a dedicated DataStore preference; **exclude it completely from `BackupModels.kt` / `BackupExporter`** so backups never leak credentials.
  - Never expose the decrypted password to any `StateFlow`, Compose UI state, or log output.
  - UI after saving displays only: connected email, `host:port`, **Replace Password**, and **Disconnect** (which wipes the sealed ciphertext).

---

## 3. Sync & Real-Time Delivery Strategies

The UI lets the user choose how emails reach PennyWise, displaying a concise **Pros / Cons** summary beside each option:

| Strategy | Compatible Auth / Source | Mechanism | Latency | Battery & UX Tradeoff (Shown in UI) |
|---|---|---|---|---|
| **1. Direct Polling + Instant Sync** | OAuth (Gmail API) or IMAP (App Password) | `WorkManager` periodic job + sync on app open + manual "Sync Now" | Configurable (`15m`, `30m`, `1h`, `6h`, or Manual) | **Pros:** Zero external servers, no persistent notification, minimal battery.<br>**Cons:** Background emails wait up to the polling interval unless you open the app. |
| **2. Self-Hosted Email Bridge (Polling + Instant Sync)** | Self-hosted VM / Email Bridge HTTP endpoint (`email-bridge/`) | Email Bridge holds 24×7 `IMAP IDLE`, caches new messages; PennyWise polls bridge HTTPS URL (`GET /v1/messages?since=...`) + syncs on app open | Configurable (`15m`+) / Instant on open | **Pros:** Email Bridge watches your inbox 24×7 without draining phone battery or holding phone sockets.<br>**Cons:** Requires hosting your own Email Bridge; background updates wait for polling interval unless paired with `ntfy`. |
| **3. Real-Time Push via `ntfy` (UnifiedPush / `ntfy` Wake-up)** | `ntfy` Android app + Email Bridge (or `ntfy` topic) | Email Bridge pushes wake-up to `ntfy` → `ntfy` delivers broadcast/UnifiedPush intent → PennyWise `BroadcastReceiver` wakes for <1s, pulls new mail, sleeps | Near real-time (1–5s) | **Pros:** Instant delivery with ~0% PennyWise battery drain and no 24×7 PennyWise foreground service.<br>**Cons:** Relies on `ntfy` app/server for push wake-ups. |
| **4. Direct `IMAP IDLE` (On-Device Push)** | IMAP + App Password | Persistent Android **Foreground Service** (`dataSync`) holding a TLS socket with RFC 2177 `IMAP IDLE` + periodic `NOOP` keepalive (~15–20 min) | Real-time (1–5s) | **Pros:** True real-time push with zero external servers or bridges.<br>**Cons:** Highest battery/RAM usage and requires a persistent Android status-bar notification. |

### Details per Strategy

1. **Configurable Polling + Instant Sync (Zero-Dependency Baseline)**
   - **Polling intervals:** `15 minutes` (Android `WorkManager` minimum), `30 minutes`, `1 hour`, `6 hours`, `Manual only`.
   - **Instant sync triggers:**
     - Explicit **"Sync Now"** action in Settings / Transactions.
     - **On-app-foreground sync** (throttled, e.g., at most once every 60 seconds) via `DefaultLifecycleObserver` / `MainActivity` resume.
   - **Incremental cursors (never re-read full inbox):**
     - **OAuth (Gmail API):** Persist `lastHistoryId` (`users.history.list(startHistoryId, historyTypes=messageAdded)`), falling back to a date-windowed `users.messages.list(q="after:...")` if `historyId` expires (`404`).
     - **IMAP:** Persist `uidValidity` + `lastProcessedUid` for `INBOX`; fetch only `UID <last+1>:*`. If `UIDVALIDITY` changes, reset cursor cleanly from a recent lookback window.

2. **Self-Hosted Email Bridge (e.g., Oracle Cloud Always-Free VM / Docker `email-bridge/`)**
   - **Settings fields:**
     - `Email Bridge Base URL` (HTTPS)
     - `Email Bridge Bearer Token` (Keystore-sealed, write-only)
     - Optional polling interval + instant sync on app open.
   - **Expected Email Bridge API contract (lightweight, stateless-friendly):**
     - `GET /v1/messages?since=<cursor>` → returns `{ "cursor": "...", "messages": [ { "id": "...", "from": "...", "subject": "...", "receivedAtMillis": 173..., "textBody": "..." } ] }`
     - `POST /v1/messages/ack` (optional) → `{ "upToCursor": "..." }` so the Email Bridge can mark/prune delivered items.
     - `GET /v1/health` → connection test button in Settings.

3. **Real-Time Wake-up via `ntfy` (UnifiedPush / Broadcast)**
   - **Settings fields:**
     - UnifiedPush distributor / `ntfy` broadcast integration toggle + optional topic/shared verification token.
   - **Flow:**
     1. Email Bridge receives email via `IMAP IDLE` on VM → publishes zero-PII wake-up ping to `ntfy`.
     2. `ntfy` Android app receives push → fires UnifiedPush `org.unifiedpush.android.connector.MESSAGE` (or `ntfy` broadcast action) to a dedicated `EmailPushReceiver` (`BroadcastReceiver`).
     3. `EmailPushReceiver` uses `goAsync()` / enqueues an expedited `OneTimeWorkRequest` to run `EmailSyncManager.syncNow()` immediately (pulling from the configured Email Bridge URL, OAuth Gmail API, or IMAP).
     4. PennyWise never stays alive 24×7.

4. **Direct `IMAP IDLE` (On-Device Foreground Service)**
   - Available only when **IMAP + App Password** mode is active.
   - Dedicated `ImapIdleService` (`android:foregroundServiceType="dataSync"`), registered in `AndroidManifest.xml` with its own notification channel in `AppNotificationChannels`.
   - Connects to `imapHost:imapPort` over TLS, selects `INBOX`, runs `SyncNow`, then enters `IDLE`.
   - Renews `IDLE` (`DONE` → `NOOP` / `IDLE`) every ~15–20 minutes (within RFC 2177's 29-minute limit) and reconnects with exponential backoff on network changes (`ConnectivityManager.NetworkCallback`).
   - Settings UI links to Android Battery Optimization exemption (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` / guidance) since OEMs kill un-exempt background sockets.

---

## 4. Normalized Email Pipeline & Future Phases

All 4 sync/auth paths produce one common model so downstream logic stays decoupled:

```kotlin
data class FetchedEmail(
    val externalId: String,      // Gmail messageId, IMAP "<uidValidity>:<uid>", or bridge id
    val sourceChannel: EmailSourceChannel, // GMAIL_OAUTH, IMAP, EMAIL_BRIDGE
    val sender: String,
    val subject: String,
    val bodyText: String,        // Plain text (or HTML-stripped text in parsing phase)
    val receivedAtMillis: Long
)
```

### Phase 1 — Email Access, Auth & Sync Infrastructure (First Implementation Milestone)
- Independent Google OAuth 2.0 (Google Drive backups + optional Gmail API) and IMAP + App Password credentials managed by `AccountConnectionCoordinator` so both can remain active simultaneously across different accounts without disconnecting Drive.
- `KeystoreSecretBox` (or generalized `DeviceSecretBox`) for write-only IMAP App Password & Email Bridge Bearer Token.
- `GmailApiClient` (REST v1 via `OkHttpClient`) + `ImapClient` (lightweight TLS `IMAPS` + `IDLE` via `SSLSocketFactory`) + `EmailBridgeClient` (`OkHttpClient`).
- `EmailSyncManager` + `EmailSyncWorker` (`WorkManager`) + `EmailPushReceiver` (`ntfy` / UnifiedPush) + `ImapIdleService` (Foreground Service).
- Local processed-message tracking (`processed_email_messages` table or bounded cursor store) so no email is processed twice.
- **SMS & Email Tracking UI** (`SettingsPages.kt` → `TrackingPage`) orders groups as `SMS`, `Email`, and `App Notifications` with independent **SMS Tracking** and **Email Tracking** switches (hiding `SMS Scan Period` / `Email Sync` when disabled without clearing credentials).
- **Email Sync Settings UI** (`PennyWiseScaffold` + Material 3 + `isDarkTheme()`) with:
  - Mode switcher (`Google OAuth` vs `IMAP + App Password`) allowing simultaneous use of both across separate accounts, plus a clean expandable **Supported Email Banks** card dynamically numbering every registered `EmailParser`'s mandatory `getBankName()` (`1. HDFC Bank`, ...), connection status readout, inline IMAP verification loader, and working `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` settings launcher
  - Sync strategy selector with short inline **Pros / Cons** cards
  - Configurable polling interval, optional **Force Re-Sync** checkbox (re-adding soft-deleted transactions across the configured `Email Scan Period`, while exempting transactions inside active Freeze Periods), **"Sync Now"** progress popup (`SmsParsingProgressDialog`) + completion Toasts (plus Toast feedback for Email Bridge saves), and `IMAP IDLE` service toggle.

### Phase 2 — Email Body Extraction, Extensible Parsers & Web Tester *(Implemented)*
- `EmailTextExtractor` (`parser-core/.../email/EmailTextExtractor.kt`): KMP-safe RFC 2822 / `.eml` header & multipart parser, RFC 2047 `Q`/`B` subject decoder, `quoted-printable` decoder, Base64 decoder, and HTML-to-text normalizer.
- `EmailParser` / `BaseEmailParser` / `EmailParserRegistry` / `EmailParserFactory`: extensible bank email parser contract requiring `getBankName()` and implemented by `HdfcEmailParser` (exposes `getSupportedSenderFilters()` so `GmailApiClient` with 4-way concurrent message fetches and `ImapClient` run server-side `FROM` queries rather than mailbox-wide `get all` queries; email subjects serve only as body-format/classification context; supports Debit & Credit card spends and reversals, UPI debits/credits/transfers, UMRN auto-debit mandates, and cheque clearings; always prioritizes email arrival timestamp and falls back to body date/time only when arrival timestamp is missing; strips company/noise suffixes via `CompiledPatterns.Cleaning`; skips non-transaction notices) and shared `InvestmentDetector` (mutual funds, brokers, clearing corporations, SIPs, NACH/ACH/ECS).
- Both `OptimizedSmsReaderWorker` and `EmailRescanWorker` promote to persistent `dataSync` foreground notifications (`ScanNotificationHelper`) showing processed count, ETA, and a **Cancel** action button so scans continue cleanly when leaving or pressing Back, and `EmailTransactionIngestionSink` parses fetched emails in parallel across `>= 4` coroutine workers before sequential arrival-order persistence.
- `pennywise-web` (`/tools/parse` & `/`): **Email** tab with raw HTML/EML paste + `.eml` file upload wired to `POST /htmx/parse-email`.

### Phase 3 — Bidirectional SMS ↔ Email Deduplication, Linked Duplicates & Conflict UI *(Implemented)*
- `EmailTransactionIngestionSink` bridges fetched/rescanned emails via `EmailParserFactory`, tagging `EMAIL:<sender>` (`EmailChannelTag`), keying by `email:${md5(externalId)}`, and running under `BankAccountMergeStore.mutationMutex` across `SmsTransactionProcessor` and `OptimizedSmsReaderWorker`.
- `TransactionDeduplication.evaluateSmsEmailMatch` runs in zero-prompt automatic mode: sorting 48h candidates by closest timestamp, checking cross-body VPA/merchant tokens and linked card-to-account numbers (`CardRepository`), and auto-linking matching pairs across all amounts (`ConfidentDuplicate`) while leaving non-matching/contradictory pairs as `Distinct` and enforcing a cluster channel partner safeguard (`hasClusterChannelPartner`) so one Email never absorbs multiple genuine SMS and vice versa.
- Confirmed duplicates across SMS ↔ Email, Notification ↔ SMS, and 12-digit UPI references are stored as linked duplicate rows (`transactions.duplicate_of_id = winnerId`) rather than silently discarded or merged in place — SMS automatically wins priority over Email even when Email arrived first, while keeping duplicates excluded from balances, analytics (with the **Exclude from analytics** toggle locked ON and greyed out on duplicate details), budgets, groups, loans, splits, goals, and AI totals, surfacing them via a subtle `"+N"` top-left corner badge in lists + centered theme-background **"See Duplicates"** tab below the Hero Card (opening directly when there is 1 duplicate or via bottom sheet when multiple, with primary **"Promote as Main"** promotion, secondary **"Mark as Non-Duplicate"** unlinking into two independent real transactions, and Delete-only overflow actions) plus 3-dot **"Merge Duplicates"** (`"Select transactions to merge"`) with cascading merge, `.pennywisebackup` export/import preservation (`BackupExporter` + `BackupImporter` replace/merge remapping of `duplicate_of_id`), and exporting them to Beancount as posting-free `custom "pennywise-duplicate-transaction"` directives (`sender`/`body` metadata) across both Settings and Transactions exports.
- Opening the app cancels any leftover notification (`EmailConflictNotifier`) and drains any legacy held items in `EmailConflictStore` through the zero-prompt deduplicator cleanly.

---

## 5. Repo Guardrails Checklist (For Implementation Time)

When implementing Phase 1+, ensure compliance with [CLAUDE.md](../CLAUDE.md):
- **Backup safety (`BackupSchemaGuardTest`):** Never store sealed credentials or OAuth tokens in `BackupModels.kt` / `AppPreferences`; any new Room entity columns must have Kotlin defaults and an API-26-safe migration (SQLite 3.18 compatible).
- **No PII:** Never log email addresses, passwords, tokens, or email bodies in release logs or tests.
- **Documentation rule:** Update `PRIVACY.md`, `README.md`, and `docs/AI_DEVELOPER_GUIDE.md` alongside the implementation PRs.
- **Verification gate:** Run `./init.sh app` (and on-device check for UI/Foreground Service/OAuth redirect).
