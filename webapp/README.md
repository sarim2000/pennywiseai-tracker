# PennyWise Web

The PennyWise expense tracker for a laptop browser: the same Material 3 look,
the same local-first ideas, no server and no account. It is a self-contained
static app - plain HTML, CSS and ES modules - so it runs with nothing installed.

> This is a web port of the Android app's ledger side. Android-only capabilities
> (SMS reading, widgets, notifications, on-device LLM) can't run in a browser;
> see the parity table below for what that means and what replaces them.

## Run it

```bash
cd webapp
node serve.mjs          # -> http://localhost:4173
```

On Windows you can also double-click `start.cmd`: it starts the server and opens
the browser.

Don't open `index.html` directly from disk - browsers block ES module imports on
`file://` (CORS), so the app only runs over `http://`. Any static server works.

Tests:

```bash
node --test             # or: npm test
```

No dependencies, no build step: `package.json` has no packages.

## Where your data lives

Everything is stored in this browser under the `localStorage` key
`pennywise.web.state.v3` - no request ever leaves the page. Use
**Settings → Data & privacy** to:

- export a backup (one JSON file with everything),
- restore a backup,
- import/export CSV,
- load a demo ledger, or clear everything.

Losing the browser profile (or clearing site data) loses the ledger, so keep an
exported backup if the data matters.

## Getting data in from your phone

### The app's own backup (best)

Export a **plain** backup from the phone's Settings → Data, then
**Settings → Data & privacy → Restore backup** here.

- Android `.pennywisebackup` (`PennyWise Backup v1.x`, JSON) is read directly:
  transactions, categories, budgets, goals, bills, accounts, tags and a few
  settings.
- iPhone `.pennywisebackup` JSON (`version` / `exportDate` payload) is read too.
- **Encrypted** exports (`PWENC` envelope) are detected but not decrypted yet:
  the app says so instead of pretending. Export a plain backup for now.

### SMS

The browser can't read your SMS inbox, so export the messages on the phone and
bring the file here (Import → *From bank SMS*):

- **Android:** install *SMS Backup & Restore* (or a similar exporter) and export
  to **XML**. That XML (`<sms address="…" date="…" body="…"/>`) is read
  directly, sender and original timestamp included. A `.txt` export with one
  message per line also works.
- **iPhone:** iOS has no built-in SMS export. You can copy messages and paste
  them into the import box (one message per line), or use a desktop Messages
  export tool if you have one.
- Pasted text works too: `Rs.450 debited from A/c XX4821 at Swiggy on 12-11-26`.

Messages are read by a generic parser that extracts amount, debit/credit,
merchant, date, currency and the account tail, and skips OTP/promo messages.
The Android app uses 183 bank-specific parsers (`parser-core`) and is more
precise; this port errs toward skipping rather than guessing.

After scanning, the messages are grouped by bank: each bank is a pill with its
count of new messages (already-imported rows are not counted), and a bar shows
their proportions. Senders no bank can be recognised from share one
**Possibly non-banking** pill, which you can open to see the messages that were
skipped. Banks whose messages produced no transactions are hidden. Pills are
selected by default - deselect a bank to leave its messages out, and only the
selected banks' transactions are imported. Under the pills, each selected bank
expands into its own section, so the preview is a hierarchy: bank → rows.
Review it before importing.

### CSV

Import → CSV drop zone. Column names are auto-detected
(`date`, `description`, `amount`, `debit`, `credit`, `currency`, ...) and every
column can be remapped before importing. Dates in `DD/MM/YYYY`,
`YYYY-MM-DD`, `12 Nov 2026`, ... are understood.

## Feature parity

| Area | Web port | Notes |
|---|---|---|
| Add / edit / delete / duplicate transactions | ✅ | amount, currency, type, merchant, category, date, account, note, tags |
| Multi-currency | ✅ | every figure is per currency; totals are never summed across currencies |
| Amount privacy (hide amounts) | ✅ | Settings → Hide amounts |
| Light / dark / AMOLED theme | ✅ | same Blue Owl palette as the app |
| Categories | ✅ | built-ins can be renamed; custom add / edit / delete |
| Budgets | ⚠️ partial | monthly limit per budget, category groups, progress; no custom cycles or rollover |
| Goals | ⚠️ partial | target/saved/contributions; no transaction-linked contributions |
| Bills / subscriptions | ⚠️ partial | manual bills, due dates, "Pay" logs an expense; no auto-detection |
| Analytics | ⚠️ partial | category donut, 6-month bars, top merchants, weekday chart, period + currency filters; no heatmap / trends / emergency runway |
| Accounts & balances | ⚠️ partial | manual accounts, opening balance + a current figure derived from transactions, balances from phone backups; no SMS-updated history or discrepancy fixes |
| Backup / restore | ✅ | web JSON, Android v1.x, iPhone payload; encrypted backups not yet |
| CSV import / export | ✅ | |
| SMS import | ✅ | generic reader (see above) |
| Demo data | ✅ | Home empty state or Settings → Data |
| Sub-categories | ❌ | imported as flat category names |
| Rules, splits, loans, trips, recurring templates, insights, share studio, achievements, period review | ❌ | not ported yet |
| Statement import (PDF / Excel) | ❌ | CSV only for now |
| AI chat | ❌ | intentionally skipped (no LLM integration) |
| SMS auto-detection, notifications, widgets, quick add, app lock | ❌ | Android-only capabilities |

## How it is built

No framework: the UI is template functions returning HTML, with delegated
events from `js/main.js`, and a small observable store. File map:

| Path | Role |
|---|---|
| `index.html` | app shell |
| `styles/tokens.css` | design tokens copied from `core/designsystem` (palette, type, spacing) |
| `styles/app.css` | layout and components |
| `js/money.js` | currency-tagged money in integer minor units, `sumByCurrency` |
| `js/models.js` | entities, defaults, state normalization |
| `js/store.js` | the single store: state, actions, persistence, backup import |
| `js/selectors.js` | filtering, per-currency totals, budget progress, chart series |
| `js/storage.js` | localStorage / memory adapters |
| `js/android-backup.js` / `js/ios-backup.js` | phone backup readers |
| `js/sms-import.js` + `js/parse-date.js` | SMS export reader and shared date parsing |
| `js/ui.js` | escaping template, components, sheets, snackbars |
| `js/router.js` | hash router |
| `js/screens/*.js` | one file per screen |
| `js/main.js` | bootstrap, shell, routing, event delegation |
| `serve.mjs` | zero-dependency static server |
| `tests/` | `node --test` suites for money, store, selectors, imports, SMS and screen rendering |
