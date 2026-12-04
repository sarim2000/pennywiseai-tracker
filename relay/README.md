# PennyWise AI relay

Cloudflare Worker that lets Claude, ChatGPT and other MCP apps — and the big-screen dashboard at `/dashboard/` — ask a user's phone about their PennyWise data (ADR 0002). It passes tool calls to the phone over the phone's WebSocket and stores or logs no money data. What it does store: a random ID per phone, a hash of the phone's secret, and OAuth grants (hashed tokens, the AI app's name).

- `npm test` — builds the dashboard, then runs end-to-end tests with a fake phone (sign-in, pairing, tool calls, revoke, dashboard headers).
- `npm run deploy` — builds the dashboard and deploys the Worker.
- Local run: the `relay-local` launch config (`wrangler dev` on :8787), then `node scripts/fake-phone.mjs http://localhost:8787` for sample data and a pairing code.

## Self-hosting

Anyone can run their own relay so nothing passes through PennyWise's. You need a Cloudflare account (the free plan is enough) and Node 22.12+.

1. `cd relay && npm ci && npm --prefix dashboard ci`
2. `npx wrangler login`
3. `npx wrangler kv namespace create OAUTH_KV` and put the printed id in `wrangler.jsonc` under `kv_namespaces`.
4. In `wrangler.jsonc`, replace the `routes` entry with your own domain (or delete it to use `*.workers.dev`), and set `vars.BASE_URL` to that same `https://` address.
5. The rate-limit `namespace_id`s must be unique in your account; change them if they clash.
6. `npm run deploy`

Then in PennyWise: Settings → Connect Claude / ChatGPT → **Use your own relay**, enter your address, and connect your AI apps again. They use `https://<your-relay>/mcp`; the dashboard is at `https://<your-relay>/dashboard/`.

## Phone API

All but registration need `Authorization: Device <deviceId>.<secret>`.

| Route | Purpose |
|---|---|
| `POST /device` | Register a phone → `{deviceId, secret}` |
| `POST /device/pair` | New 6-digit pairing code, valid 5 minutes |
| `GET /device/connect` | WebSocket for an AI session. Receives `{type:"call",id,name,arguments}`, answers `{type:"result",id,result}`; `ping` → `pong` |
| `GET /device/connections` · `DELETE /device/connections/:id` | List or revoke AI connections |
| `DELETE /device` | Reset: revoke every connection and forget the phone |

## iPhone reviewed changes

Set `PENNYWISE_REVIEWED_WRITES=YES` on the relay to accept an iPhone's explicit version 2 through 7 session request. The setting defaults to off. Existing Android sessions use the original protocol. In an iPhone reviewed session, recent OAuth grants add `propose_create_category` and `get_change_status` to the read tools. Version 3 adds `propose_set_merchant_aliases`, version 4 adds `propose_update_transactions`, and version 5 adds budget and goal proposals. Version 6 adds `propose_categorize_merchants`, `propose_create_rule`, `propose_update_rule` and `propose_delete_rule`. Version 7 adds investment buckets to budget proposals. Clients can refresh `tools/list` after the phone starts the session.

To turn it on, add `"PENNYWISE_REVIEWED_WRITES": "YES"` to `vars` in `wrangler.jsonc` and deploy. A variable set only in the Cloudflare dashboard is dropped by the next `wrangler deploy`. While it is unset, the relay answers a reviewed session request with 403 `reviewed_writes_unavailable` and the proposal tools say they are unavailable. AI apps that signed in before this relay version get proposal tools only after they sign in again. A reviewed session lasts at most an hour. If the relay restarts during one, it closes the phone's socket with 4001 and the phone ends the session.

The connector sends a UUID idempotency key with each distinct proposal. The phone stages the proposal and the relay acknowledges it on the same socket before PennyWise displays the approval. The connector can query the returned operation ID with its original grant. The relay keeps operation IDs in memory for the live session. The phone checks the ledger before applying the approved proposal. For merchant names, one proposal contains one to 20 `{merchant, alias}` pairs. Use an empty alias to remove a display name. The phone applies the batch in one transaction. The connector can retrieve the outcome while that reviewed session is active.

A transaction proposal contains up to 100 updates. Each uses a string ID from `search_transactions` and at least one of `category`, `tags` and `excluded_from_analytics`. Supplying tags replaces the whole list. An empty list clears it. The phone applies the reviewed metadata edits together and reports a stale proposal if any reviewed row or requested category changed.

Planning proposals use exact decimal strings and IDs from `list_budgets` or `list_goals`. A new budget or goal uses the phone’s display currency when a currency is omitted. Budget edits use the currency of the existing budget. Query the corresponding list after an approved create to obtain the new ID. Deletions require an additional local confirmation on the phone.

In version 7, one entry in `categories` may set `match_type` to `INVESTMENT`. This bucket counts eligible investment transactions across categories in the budget’s currency. A named ordinary category can coexist with a typed bucket of the same name. Follow the discriminator returned by `list_budgets`. Updating or deleting a budget with an investment bucket requires a version 7 reviewed session.

Merchant category proposals accept up to 20 mappings with `merchant`, `category` and optional `from_category`, which defaults to Others. Use original merchant names from `search_transactions` and category names from `list_categories`. A proposed rule update or deletion uses its ID from `list_rules`. Rule previews that also apply to past transactions require an enabled category-only rule. The phone shows the affected rows and caps them at 500 per proposal. Removing a rule requires an additional confirmation for the rule and its audit history.
