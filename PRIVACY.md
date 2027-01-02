# Privacy Policy

**Last Updated: December 2026**

## Our Commitment to Privacy

PennyWise AI is built with privacy as the core principle. We believe your financial data should remain yours alone.

## On-Device Processing

**Transaction processing and AI run locally on your device.** AI features use an on-device LLM (Qwen 2.5, via Google AI Edge LiteRT-LM). The only data that ever leaves your device goes through the explicit outbound requests listed under Internet Permission below:

- ✅ **On-device AI** - Parsing and AI processing run locally; your transaction database never uploads anywhere
- ✅ **No data collection** - No analytics, telemetry, or accounts; the one exception is the parse-report flow (see Internet Permission)
- ✅ **No tracking** - No analytics, no telemetry, no user tracking
- ✅ **No ads** - No advertising networks or tracking pixels
- ✅ **Offline AI** - Once downloaded, AI works completely offline

## Data Storage

### What We Store (Locally Only)
- Transaction details extracted from SMS (amount, merchant, date, category)
- The bank message each transaction came from, so you can check it, and messages from businesses that the app couldn't read (listed in Unrecognized)
- Your custom categories and notes
- App preferences and settings

### Where It's Stored
- All data is stored in a local SQLite database on your device
- Database is protected by Android's app sandboxing
- Data is only accessible to PennyWise AI app

### Data Deletion
- Uninstalling the app completely removes all data
- You can delete individual transactions at any time. A deleted transaction is hidden and its record stays on your phone, so the same message can't add it again; Delete All Transactions removes every transaction, but message text saved with a balance, a subscription or in Unrecognized can remain. Uninstalling removes everything
- Export your data before uninstalling if you want to keep records

## Permissions

### SMS Permissions (Read-Only)
- **`READ_SMS` / `RECEIVE_SMS`**: to read bank transaction SMS as they arrive
- **Scope**: Read-only access, we cannot send or modify messages
- **Processing**: SMS parsing happens entirely on-device
- **Storage**: The extracted transaction is stored with the text of its bank message, on your phone only. An SMS from a business sender that the app can't read may be kept in Unrecognized, also on your phone only, so you can add or report it. Texts from phone numbers are not kept there unless you taught the app to read that sender

### Notifications (`POST_NOTIFICATIONS`)
- Subscription due-date reminders and budget alerts

### Biometrics (`USE_BIOMETRIC`)
- Optional app lock via fingerprint or face unlock

### Contacts (`READ_CONTACTS`, off by default)
- PennyWise ships this permission for one opt-in feature: contact lookup, which can resolve a UPI VPA like `merchant@ybl` into a name from your address book so merchant lists read naturally
- The lookup runs on-device and the feature stays dormant until you enable it in Settings

### Microphone (`RECORD_AUDIO`, asked on your first mic tap)
- Used only while you dictate a chat message. The words fill the message box; nothing is sent until you tap Send
- PennyWise never records or stores audio. Speech is turned into text by your phone's own speech recognition service
- By default that service runs **on your phone**. Languages it can recognize offline can be downloaded from the voice language menu (the download comes from your phone's speech service, not from PennyWise)
- A phone language that can't be recognized offline (for example Arabic on Google's recognizer today) is offered as **online** voice, marked with a cloud. Picking one asks first and names the service. Once you agree, voice in any such online language goes to that service over the internet; languages recognized on your phone stay offline. Switching your phone's default speech service asks again

### Internet Permission
- **Model Download**: One-time download of the ~1.5GB Qwen 2.5 model from a public Cloudflare R2 bucket, verified against a SHA-256 checksum before use
- **Exchange Rates**: Multi-currency features fetch current rates from open.er-api.com; only the currency code is sent
- **Parse Reports**: The "report a parsing problem" action opens pennywise.zynth.dev with the SMS text and sender ID pre-filled. The link also carries an encrypted device identifier — your Android device ID plus a timestamp, RSA-encrypted on-device before it leaves. Opening the page sends these details to the server right away to generate a parsed preview; submitting the report itself remains a separate user action
- **AI Access (optional, off by default)**: Only while you have started an AI session, answers to a connected AI app's questions travel from your phone through PennyWise's relay (see "Connected AI Apps" below)
- **Online voice (optional)**: Only for voice languages marked online, and only after you agreed for that speech service, your speech goes to your phone's default speech service (see Microphone above). PennyWise itself receives nothing
- **Webhooks (optional)**: Only if you set one up, your transactions, budgets, accounts and subscriptions (whichever you pick) are sent to the address you enter. Message text is not included
- **App Updates**: Google Play Store variant uses Play Services for app updates (F-Droid variant does not)
- **After Model Download**: AI works completely offline, no internet required for core features

No location or camera permission is requested.

## Gmail (optional, in testing)

Reading bank alert emails is off until you turn it on, and isn't in the public app yet. [The privacy page](https://pennywise.zynth.dev/privacy#gmail) covers it in full:

- **Access**: read-only (`gmail.readonly`). Google has no narrower permission for reading alert text, but PennyWise searches for and downloads only mail from the bank addresses listed in the app and any you add
- **Use**: only to add payments and balances to your records. Your phone talks to Google directly; email doesn't pass through a PennyWise server
- **Storage**: the transaction with its alert text, unread payment-like emails, your Gmail address, your senders and whether email reading has ever been on, on your phone only
- **Sharing**: nothing goes to our servers. Connected AI apps don't get transactions that came from email and, once email reading has been on, don't get account balances, subscriptions, budget spending or the amount saved in goals linked to transactions either. Reporting an email opens an empty GitHub form. It leaves your phone only if you set up a webhook (the data you pick, including balances) or share a backup or export
- **Stopping**: turning it off also removes PennyWise's access at Google
- PennyWise's use and transfer of information received from Google APIs will adhere to the [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy), including the Limited Use requirements

## Third-Party Services

PennyWise AI does **NOT** use:
- ❌ Cloud storage, backup, or sync of your transaction data
- ❌ Analytics services (Google Analytics, Firebase, etc.)
- ❌ Crash reporting services
- ❌ Advertising networks
- ❌ Social media SDKs
- ❌ Payment processors

**Note**: The Google Play Store variant includes Play Services for app updates only. The F-Droid variant has no Google services.

## AI Features

### On-Device AI Assistant
- Uses the Qwen 2.5 model (1.5GB download) via Google AI Edge LiteRT-LM
- Model runs entirely on your device; inference needs no network
- After initial download, no internet connection required
- Chat history is saved locally in the app's database so conversations survive restarts; it's never transmitted
- AI insights are generated locally from your local transaction data
- Model file stored in app's private storage

### Connected AI Apps (optional, Pro)
You can connect Claude, ChatGPT or another app that supports MCP so it can answer questions about your spending. It is off until you set it up, and it only works while an AI session you started is running on your phone. You pick how long it lasts, or keep it on until you turn it off.

- **Your data stays on your phone.** The AI app sends questions to PennyWise's relay (a Cloudflare Worker at ai.pennywise.zynth.dev), which passes them to your phone over a connection your phone opened. Your phone answers from its local database and the answer goes back the same way. The relay never stores or logs questions or answers; its code is in this repository under `relay/`.
- **What the relay stores**: a random ID for your phone, a hash of its secret, and your connected AI apps (their names and hashed sign-in tokens). Nothing about your money.
- **What an AI app can read**: transactions (date, merchant or payee name, category, type, tags, whether it counts in analytics, amount and currency, bank with the last 4 digits of the account), account balances and the credit card bills you entered, and active subscriptions. It can search your whole history, across all profiles, up to 200 transactions per request. Payee names can include people's names for transfers.
- **Budgets and goals**: it can read them (names, limits, targets, amounts saved, deadlines) and, only while you allow changes, add, change or delete them.
- **If email reading has ever been on**: it doesn't get account balances, credit card dues, subscriptions, budget spending or the amount saved in goals linked to transactions (see [Gmail](#gmail-optional-in-testing)).
- **What it never gets**: transactions read from your email, SMS text, full account numbers, UPI or reference numbers, receipts, loans or your settings.
- **Notes**: it gets the notes on your transactions only while you have Share notes with AI apps on, which is off by default. A note can hold what you wrote and what a bank statement or file import put there, including a reference number.
- **Changes**: it cannot change anything unless you turn on Let AI apps make changes, and never deletes transactions.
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