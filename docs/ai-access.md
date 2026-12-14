# AI access: Claude, ChatGPT and the dashboard

PennyWise lets AI apps — and a big-screen dashboard on a computer — read and optionally propose or apply changes to your financial data while you allow it. Your data stays on your phone: during an **AI session** the app's questions travel through PennyWise's relay to your phone, your phone answers from its own database, and the answer goes back the same way. The relay never stores or logs them. Design: [ADR 0002](adr/0002-ai-access-via-worker-relay.md).

## Connect Claude or ChatGPT (once)

1. On your phone: **Settings → AI Features → Connect Claude / ChatGPT**.
2. Read and tap **Accept** on the **AI Caution** notice (which reminds you that while your transaction database is stored locally and the app is 100% open source, connecting an online AI assistant shares queried summaries with that provider under its privacy policy; pressing Back navigates away without enabling the screen).
3. In Claude (claude.ai → Settings → Connectors → Add custom connector) or ChatGPT (Settings → Connectors), add the URL shown in the app: `https://ai.pennywise.zynth.dev/mcp`.
4. When it asks you to sign in, tap **Get pairing code** in PennyWise and enter the 6-digit code. Codes last 5 minutes and work once.

The connection then shows under **Connected apps**, where you can disconnect it any time. Connectors added on claude.ai also work in the Claude phone and desktop apps.

## Ask questions

1. Start an **AI session** in the app (5, 15 or 30 minutes), or tap the **PennyWise AI** tile in Quick Settings. A notification shows while it's on, with **+15 min** and **Stop**.
2. Ask the AI app anything, for example “What did I spend on food last month?” or “Which subscriptions renew this week?”.

Outside a session the AI app gets a message telling you to start one. Nothing can reach your data then.

If you reinstall PennyWise or clear its data, apps connected before can't reach your phone any more. Remove the PennyWise connector in the AI app and add it again with a new pairing code. If you don't, the AI app asks you to sign in again by itself once the old install has been silent for 30 days.

## Dashboard on a computer

Open `https://ai.pennywise.zynth.dev/dashboard/` on a computer, click **Connect to my phone**, and enter a pairing code. It shows your spending over time, a category-by-month view, comparisons with the previous period, spending by account and weekday, your full transaction history with filters and CSV download, and your accounts and subscriptions. It needs an AI session on, like any AI app, and appears as “PennyWise dashboard” in your connected apps.

## What AI apps can and can't do

- **Can read:** transactions (including IDs, merchant aliases, date, merchant or payee, category and split-category breakdowns, type, amount, net amount after reimbursement offsets, lent split-bill shares, currency, bank and last 4 digits of the account, tags, transaction group, profile, location coordinates if recorded), account balances, categories, user-created smart rules (with SMS text and notes masked), aliases, profiles, card dues/statement days (tracking-only accounts stay hidden unless explicitly requested), active subscriptions and manual recurring templates, and your budgets, savings goals, and loans.
- **Write modes (configurable on the AI Access screen):**
  - **Review & Approve Proposals (default):** AI apps only receive `propose_*` and `get_change_status` tools (`propose_create_category`, `propose_set_merchant_aliases`, `propose_update_transactions`, plus budget/goal/rule/merchant classification proposals). Every proposal stages on your phone with a notification and requires you to tap **Approve** or **Decline** in PennyWise before touching the database.
  - **Direct Auto-Apply:** Opt-in mode allowing AI write tools to run immediately during an active session.
  - **Read-only:** Rejects both write tools and write proposals.
- **Built-in fork safeguards (always enforced):** Write operations are automatically refused while **Demo Mode** is active, frozen transactions (`isFrozen` / active **Freeze Periods**) and duplicate records (`duplicateOfId != null`) cannot be modified, and category/tag edits automatically maintain mutual exclusivity for `#Needs` / `#Wants`.
- **Never get:** SMS text, full account numbers, UPI or reference numbers, notes/descriptions, receipts, ignored accounts, or settings.
- Amounts always come with their currency; totals are never added across currencies.
- The AI app's provider (for example Anthropic or OpenAI) sees the answers it receives, under its own privacy policy.

## Custom relay server (Advanced — Experts Only)

Most users do not need this—the app connects through the default relay out of the box. For full control, developers and experts can self-host the included **Node/SQLite** `relay/` server anywhere using Docker ([relay/README.md](../relay/README.md)), which supports both standard MCP sessions and reviewed proposal staging (`PENNYWISE_REVIEWED_WRITES`, enabled by default). Enter its `https://` address under **Custom relay server (Advanced)** (`Experts Only`). Switching relays disconnects every AI app; connect them again with the new address.
