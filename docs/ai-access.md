# AI access: Claude, ChatGPT and the dashboard

PennyWise Pro can let AI apps — and a big-screen dashboard on a computer — read your data while you allow it. Your data stays on your phone: during an **AI session** the app's questions travel through PennyWise's relay to your phone, your phone answers from its own database, and the answer goes back the same way. The relay never stores or logs them. Design: [ADR 0002](adr/0002-ai-access-via-worker-relay.md).

## Connect Claude or ChatGPT (once)

1. On your phone: **Settings → AI Features → Connect Claude / ChatGPT**.
2. In Claude (claude.ai → Settings → Connectors → Add custom connector) or ChatGPT (Settings → Connectors), add the URL shown in the app: `https://ai.pennywise.zynth.dev/mcp`.
3. When it asks you to sign in, tap **Get pairing code** in PennyWise and enter the 6-digit code. Codes last 5 minutes and work once.

The connection then shows under **Connected apps**, where you can disconnect it any time. Connectors added on claude.ai also work in the Claude phone and desktop apps.

## Ask questions

1. Start an **AI session** in the app (15, 30 or 60 minutes, or until you turn it off), or tap the **PennyWise AI** tile in Quick Settings for 30 minutes. A notification shows while it's on, with **Stop**, and **+15 min** on a timed one. Restarting the phone ends any session.
2. Ask the AI app anything, for example “What did I spend on food last month?” or “Which subscriptions renew this week?”. With changes allowed, you can also ask it to tidy up, for example “file everything from Swiggy and Zomato under Food” or “make a rule that puts my rent payments in Housing”.

Outside a session the AI app gets a message telling you to start one. Nothing can reach your data then.

If you reinstall PennyWise or clear its data, apps connected before can't reach your phone any more. Remove the PennyWise connector in the AI app and add it again with a new pairing code. If you don't, the AI app asks you to sign in again by itself once the old install has been silent for 30 days.

## Dashboard on a computer

Open `https://ai.pennywise.zynth.dev/dashboard/` on a computer, click **Connect to my phone**, and enter a pairing code. It shows your spending over time, a category-by-month view, comparisons with the previous period, spending by account and weekday, your full transaction history with filters and CSV download, and your accounts and subscriptions. It needs an AI session on, like any AI app, and appears as “PennyWise dashboard” in your connected apps.

## What AI apps can and can't see

- **Can read:** transactions (date, merchant or payee, category, type, tags, whether it counts in analytics, amount and currency, bank and last 4 digits of the account), account balances, the card bills you entered (statement amount, paid, left to pay, due date), and active subscriptions, with how much of an EMI is paid and when it ends — across your whole history and all profiles.
- **Also read:** your budgets (name, period, limit, what is spent and the categories each covers) and goals (name, target, amount saved, deadline). They are in one currency each, so nothing is added across currencies.
- **Never get:** SMS text, full account numbers, UPI or reference numbers, receipts, loans or settings.
- **Notes only if you allow it.** Turn on **Share notes with AI apps** on the same screen to send each transaction's note with it. It's off by default. A note can hold what a bank statement or file import put there, including a reference number. Rules that read or write notes are still made only in the app.
- **Change nothing unless you allow it.** Turn on **Let AI apps make changes** on the Connect Claude / ChatGPT screen to let them create categories and rules, add, change or delete budgets and goals (not the money saved toward a goal), set a merchant's category (for its future transactions, and its past ones still in Others) or display name. It's off by default, and the AI app asks you before each change. They can never delete transactions or edit amounts.
- Amounts always come with their currency; totals are never added across currencies.
- The AI app's provider (for example Anthropic or OpenAI) sees the answers it receives, under its own privacy policy.

## Use your own relay

For full control, run the open-source relay on your own Cloudflare account ([relay/README.md](../relay/README.md#self-hosting)), then in the app open **Use your own relay** and enter its `https://` address. Switching relays disconnects every AI app; connect them again with the new address.

## iPhone development builds

Open **Settings → Integrations → AI Access** inside the ledger you want to share. Register with the standard relay or enter your own HTTPS relay origin. Use the displayed connector URL and a one-time pairing code. You can refresh the list of connections, disconnect an app, or revoke this profile's relay registration from the same screen.

Start a 15-, 30- or 60-minute read-only session. iOS ends the connection when PennyWise leaves the foreground, the app locks, or you switch or erase the profile. A new session requires another explicit start. Each profile has a separate registration stored in this device's Keychain. Erasing a profile deletes the local registration and closes the connection. Use **Remove Relay Registration** to revoke the paired apps on the relay before erasing a profile.

The iPhone replies to transaction searches, spending summaries, and queries for accounts, categories, subscriptions, budgets and goals. It can list supported rules and count past transactions that would change under a supported category rule. Transaction responses exclude SMS text, references, notes and receipts. App Store builds require explicit enablement through `PENNYWISE_AI_RELAY_ENABLED=YES` after the production entitlement and consent policy is approved. [Apple WebSocket API](https://developer.apple.com/documentation/foundation/urlsessionwebsockettask)

With a compatible relay, a development build also offers **Start Reviewed Session**. Version 7 adds investment buckets to budget proposals. The compatibility menu offers merchant category and smart-rule proposals for version 6, planning proposals for version 5 and narrower permissions for versions 2–4. Keep AI Access visible and review each proposal there. Transaction, planning, rule and merchant category proposals expire after five minutes. Category creation and display-name proposals expire after one minute. Leaving the screen, locking the app or changing profiles ends the reviewed session. Connectors paired before the relay supports reviews need a new pairing, and may need to refresh their tool list after you start the session.

The connector can check the proposal status. Approval happens on the phone. The app shows before-and-after values and the historical rows that would change. The batch applies together if the ledger still matches the preview. Merchant classification saves the chosen category for eligible new captures and can move eligible history from a selected source category. Rules can use merchant, bank, category or transaction type conditions and assign categories or types. Only an enabled rule with one category assignment can also change past transactions. Rule deletion requires a second confirmation and removes the rule’s listed audit entries. Past classifications stay in the ledger. A budget or goal preview identifies its currency, schedule or deadline, and needs a second confirmation for deletion. Reviewed sessions need a relay configured with `PENNYWISE_REVIEWED_WRITES=YES`. Production iPhone builds also need `PENNYWISE_AI_REVIEWED_WRITES_ENABLED=YES` under the approved entitlement and consent policy.
