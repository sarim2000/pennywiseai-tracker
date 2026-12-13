# Privacy Policy

**Last Updated: October 2026**

## Our Commitment to Privacy

PennyWise AI is built with privacy as the core principle. We believe your financial data should remain yours alone.

## Local-First & Open Source Transparency

**Your transaction database is stored locally on your device, and PennyWise is 100% open source and auditable.** Local AI chat features use an on-device LLM (`Qwen2.5-1.5B-Instruct`, `Qwen3-0.6B`, or `Gemma 3 1B-IT`, via Google AI Edge LiteRT-LM) so downloaded chat models work offline. Outbound network connections only occur for explicit, user-configured features listed under Internet Permission below:

- ✅ **100% Open Source & Auditable** - Every network call and storage path can be inspected in this repository
- ✅ **No data collection** - No analytics, telemetry, or PennyWise-operated accounts
- ✅ **No tracking** - No analytics, no telemetry, no user tracking
- ✅ **No ads** - No advertising networks or tracking pixels
- ✅ **Offline Local AI** - Once downloaded, the local LLM works completely offline

## Data Storage

### What We Store (Locally Only)
- Transaction details extracted from SMS (amount, merchant, date, category)
- Your custom categories and notes
- App preferences and settings

### Where It's Stored
- All data is stored in a local SQLite database on your device
- Database is protected by Android's app sandboxing
- Data is only accessible to PennyWise AI app

### Data Deletion
- Uninstalling the app completely removes all data
- You can delete individual transactions at any time
- Export your data before uninstalling if you want to keep records

## Permissions

### SMS Permissions (Read-Only)
- **`READ_SMS` / `RECEIVE_SMS`**: to read bank transaction SMS as they arrive
- **Scope**: Read-only access, we cannot send or modify messages
- **Processing**: SMS parsing happens entirely on-device
- **Storage**: Only extracted transaction fields are stored, not full messages

### Notifications (`POST_NOTIFICATIONS`)
- Subscription due-date reminders and budget alerts

### Biometrics (`USE_BIOMETRIC`)
- Optional app lock via fingerprint or face unlock

### Contacts (`READ_CONTACTS`, off by default)
- PennyWise ships this permission for one opt-in feature: contact lookup, which can resolve a UPI VPA like `merchant@ybl` into a name from your address book so merchant lists read naturally
- The lookup runs on-device and the feature stays dormant until you enable it in Settings

### Internet Permission
- **Model Download**: Optional download of one or more on-device LiteRT-LM models (`Qwen2.5-1.5B-Instruct` 1,524 MB, `Qwen3-0.6B` 585 MB, or `Gemma 3 1B-IT` 557 MB) from public Hugging Face repositories, running via an ongoing foreground service notification with Cancel/Resume support (checksum verification removed so upstream repo updates never block model loads)
- **Exchange Rates**: Multi-currency features fetch current rates from open.er-api.com; only the currency code is sent
- **Parse Reports**: The "report a parsing problem" action opens pennywise.zynth.dev with the SMS text and sender ID pre-filled. The link also carries an encrypted device identifier — your Android device ID plus a timestamp, RSA-encrypted on-device before it leaves. Opening the page sends these details to the server right away to generate a parsed preview; submitting the report itself remains a separate user action
- **AI Access (optional, off by default)**: Only while you have started an AI session, answers to a connected AI app's questions travel from your phone through PennyWise's relay (see "Connected AI Apps" below)
- **Email Sync (optional, off by default)**: If you connect Email Sync under Settings → Tracking → Email Sync using either Google OAuth (`gmail.readonly` + `drive.file`), IMAP + App Password, or your own self-hosted Email Bridge (`email-bridge/`), PennyWise fetches new email metadata/bodies directly from Gmail, your configured IMAP server, or your Email Bridge. IMAP App Passwords and Email Bridge secrets are encrypted with Android Keystore AES-256-GCM, are never retrievable in the UI, and are never included in backups. Real-time `ntfy` wake-up mode listens only for local `ntfy`/UnifiedPush wake-up broadcasts on your device.
- **App Updates**: Google Play Store variant uses Play Services for app updates (F-Droid variant does not)
- **After Model Download**: Local AI chat runs offline without internet; network access is only used for optional features you enable (such as Email Sync, Google Drive backup, exchange rates, or AI Access)

No location, camera, or microphone permission is requested.

## Third-Party Services

PennyWise AI does **NOT** use:
- ❌ PennyWise-operated cloud servers collecting or storing your transaction database
- ❌ Analytics services (Google Analytics, Firebase, etc.)
- ❌ Crash reporting services
- ❌ Advertising networks
- ❌ Social media SDKs
- ❌ Payment processors

**Note**: The Google Play Store variant includes Play Services for app updates only. The F-Droid variant has no Google services.

## AI Features

### Local AI Chat Assistant
- Choose from three on-device LiteRT-LM models: `Qwen2.5-1.5B-Instruct` (1,524 MB), `Qwen3-0.6B` (585 MB), or `Gemma 3 1B-IT` (557 MB)
- You can download multiple models and switch the active chat model from Settings without clearing your chat history
- Model runs entirely on your device; inference needs no network
- After initial download, no internet connection required
- Chat history is saved locally in the app's database so conversations survive restarts; it's never transmitted
- AI insights are generated locally from your local transaction data
- Model file stored in app's private storage

### Connected AI Apps (optional, Pro)
You can optionally connect Claude, ChatGPT or another app that supports MCP so it can answer questions about your spending. Opening **Connect Claude / ChatGPT** displays an explicit **AI Caution** notice that you must tap **Accept** on (or press Back to leave) acknowledging that connected online AI assistants receive queried summaries. It is off until you set it up, and it only works while you have started a timed AI session (5, 15, or 30 minutes) on your phone. Custom self-hosted relay configuration is hidden under **Custom relay server (Advanced · Experts Only)**.

- **Your data stays on your phone.** The AI app sends questions to PennyWise's relay (a Cloudflare Worker at ai.pennywise.zynth.dev), which passes them to your phone over a connection your phone opened. Your phone answers from its local database and the answer goes back the same way. The relay never stores or logs questions or answers; its code is in this repository under `relay/`.
- **What the relay stores**: a random ID for your phone, a hash of its secret, and your connected AI apps (their names and hashed sign-in tokens). Nothing about your money.
- **What an AI app can read**: transactions (date, merchant or payee name, category and split-category breakdowns, type, amount and currency, net amount after reimbursement offsets, lent split-bill shares, bank with the last 4 digits of the account, tags, transaction group, profile, and location coordinates if recorded; text search can also match local descriptions without sending note text off-device), account balances, aliases, profiles, and credit card dues/statement days (tracking-only accounts stay hidden unless explicitly requested), active subscriptions and manual recurring templates, and your financial plan (active budgets with spending progress, savings goals, and personal loans/splits). It can search your whole history, across all profiles, up to 200 transactions per request. Payee names can include people's names for transfers.
- **What it never gets**: SMS text, full account numbers, UPI or reference numbers, notes/descriptions, receipts, ignored accounts, or your settings. It cannot add, change or delete anything.
- **The AI provider** (for example Anthropic or OpenAI) receives the answers it reads, under its own privacy policy.
- **Control**: stop the session any time from the notification, disconnect one app or all of them in Settings → Connect Claude / ChatGPT. Disconnecting all also deletes your phone's ID from the relay.

## Data Export

When you export your data:
- CSV/PDF files are created locally on your device
- You control where to share or save them
- No automatic uploads or backups

## Open Source Transparency

PennyWise AI is fully open source:
- Review our code at [GitHub](https://github.com/sarim2000/pennywiseai-tracker)
- Verify our privacy claims yourself
- Contribute to make it even better

## Children's Privacy

PennyWise AI is not directed at children under 13. We do not knowingly collect information from children.

## Changes to Privacy Policy

Any changes to this privacy policy will be:
- Updated in the app repository
- Reflected in the "Last Updated" date
- Communicated through release notes

## Contact

For privacy concerns or questions:
- Open an issue on [GitHub](https://github.com/sarim2000/pennywiseai-tracker/issues)
- Join our [Discord community](https://discord.gg/H3xWeMWjKQ)

## Summary

**Your financial data lives on your phone.** Transactions, balances, budgets, and chat history all sit in a local database inside the app sandbox, and uninstalling removes everything. PennyWise has no analytics or cloud-sync backend; the outbound requests listed under Internet Permission are the complete list.

---

*PennyWise AI - Privacy-first expense tracking with on-device AI*