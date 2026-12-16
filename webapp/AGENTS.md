# webapp/ - agent guide

`webapp/` is the self-contained browser port of the PennyWise ledger: plain HTML,
CSS and ES modules over `localStorage`. No server, no build step, no npm
dependencies. It is not `pennywise-web/` (the marketing site / user guide served
by Ktor) and not the Android `app/`.

Read the root `AGENTS.md` first. This file only covers what is specific to this
directory.

## Quick start

```bash
cd webapp
node serve.mjs        # http://localhost:4173 (PORT=8080 overrides)
```

On Windows, `start.cmd` starts the server and opens the browser.

Do **not** open `index.html` from disk: browsers block ES module imports on
`file://` (CORS, origin `null`). Any static server works.

Tests (Node 18+, no packages):

```bash
cd webapp
node --test           # discovers tests/*.test.mjs
```

`node --test tests/` fails on Node 24 ("Cannot find module .../tests"); run
`node --test` with no argument, or a glob.

## Tech stack

| Layer | Choice |
|---|---|
| UI | Hand-written HTML templates + CSS, no framework |
| Templating | `html` tagged template (`js/ui.js`) that escapes every interpolation; `raw()` marks trusted markup |
| Icons | Inline SVG (`js/icons.js`), no icon font, fully offline |
| Routing | Hash router (`js/router.js`), e.g. `#/transactions?type=EXPENSE` |
| State | One observable store with actions (`js/store.js`) |
| Persistence | `localStorage` adapter (`js/storage.js`); in-memory adapter in tests |
| Tests | Node's built-in test runner (`node --test`) |
| Server (dev) | Zero-dependency `node:http` static server (`serve.mjs`) |
| Font | Google Sans Flex, copied from `core/designsystem/src/main/res/font/` (OFL) |
| Design tokens | Ported from `core/designsystem/.../ui/theme` into `styles/tokens.css` |

No package is installed and none should be added without asking.

## Version info

- `package.json` version: `0.1.0`
- Displayed app version: `APP_VERSION` in `js/screens/settings.js` - keep it in
  sync with `package.json`.
- State schema: `STATE_VERSION` in `js/models.js` (currently `3`).
- Storage key: `pennywise.web.state.v3` (`STORAGE_KEY` in `js/models.js`). A
  schema change that is not backward compatible bumps both the version and the
  key; `normalizeState` can absorb additive changes without a bump.
- Backup wrapper: `pennywise-web-backup` (written by `store.exportBackup()`).

## Directory map

```
webapp/
  AGENTS.md               this file
  README.md               user-facing overview, parity table, import formats
  package.json            no deps; type: module; scripts start/test
  serve.mjs               zero-dep static server, serves this directory
  start.cmd               Windows launcher (server + browser)
  index.html              the only page: #app, #overlay-root, #snackbar-root
  assets/
    favicon.svg
    fonts/google_sans_flex.ttf
  styles/
    tokens.css            colours (light/dark/AMOLED), type scale, spacing, shape, motion
    app.css               layout + every component class
  js/
    main.js               bootstrap: store, theme, shell, routes, event delegation
    router.js             parseHash / navigate / replace / back / buildQuery
    storage.js            localStorageAdapter / memoryAdapter
    store.js              state + all actions + persistence + backup import
    models.js             entities, defaults, normalizeState, helpers
    selectors.js          filtering, per-currency totals, budgets, chart series
    money.js              currency-tagged money in integer minor units
    dates.js              local-date helpers, period ranges
    parse-date.js         one date parser shared by CSV and SMS import
    duplicates.js         cross-source duplicate matcher
    sms-import.js         SMS export reader (XML / text), bank grouping
    opening-balance.js    "set / move opening balance" prompt + suggestion math
    android-backup.js     Android .pennywisebackup reader
    ios-backup.js         iPhone .pennywisebackup reader
    seed.js               deterministic demo ledger
    icons.js              inline SVG icon set + owl mascot
    ui.js                 escaping template, components, sheets, snackbars
    screens/
      home.js             dashboard
      transactions.js     list, search, filters, sorting, account dropdown
      add.js              add/edit transaction (also serves #/edit/<id>)
      detail.js           transaction detail
      plan.js             budgets / bills / goals
      analytics.js        insights, donut, bars, merchants, weekdays
      settings.js         settings hub + categories / accounts / data pages
      import.js           CSV mapping, SMS import and preview
  tests/
    money.test.mjs        minor units, parsing, formatting, multi-currency totals
    store.test.mjs        store actions, budgets, goals, bills, dedupe, backup
    screens.test.mjs      renders every screen against a seeded store
    import.test.mjs       CSV parsing, mapping, row conversion
    sms-import.test.mjs   SMS reading, bank grouping, preview/summary
    duplicates.test.mjs   exact / same-day / message / payee matching
    accounts.test.mjs     opening balances and derived account figures
    android-backup.test.mjs  Android backup mapping
    ios-backup.test.mjs      iPhone backup mapping
    cleanup.test.mjs      unknown-currency review actions
```

## Architecture rules

### Money

- Amounts are `{ amountMinor: integer, currency: "INR" }` - never bare floats,
  never a number without its currency.
- Total a list with `sumByCurrency()` -> `Map<currency, minor>`. Never add
  across currencies; `addMoney()` throws on a mismatch on purpose.
- Format with `formatMinor(minor, code, { masked, signPrefix, locale })`.
  Unknown codes print as the code itself (`ART 123.00`) - that is how a bad
  imported currency shows up.
- Expenses are stored positive with a type; `signedMinor(tx)` gives the signed
  ledger effect (income +, spending -, transfer/investment 0).

### State

- Screens read `ctx.store.getState()` and call store actions; the router
  re-renders on every store change (`store.subscribe`).
- `store.mutate()` works on a `structuredClone`, then persists and notifies
  once. Bulk actions (e.g. `deleteTransactions`) exist so a batch is one change.
- `normalizeState()` is the compatibility layer: every entity field must have a
  fallback there, so older backups and stored state keep loading. Add new
  fields there when you add them to the model.
- Money/totals are derived in `selectors.js`, not stored.

### Screens and events

Each screen is a default export:

```js
export default {
  id: 'transactions',
  title: 'Transactions',
  tab: 'transactions',      // nav highlight; null for settings
  header: 'tab' | 'push',    // push shows a back arrow
  render(ctx) { ... },      // returns SafeHTML
  mount(ctx) { ... },       // optional, after render (DOM listeners)
  actions: { 'action-name': (el, event, ctx) => {} },
  forms: { 'form-name': (form, ctx) => {} },
  changes: { 'change-action': (el, event, ctx) => {} },
  files: { 'file-action': async (file, el, ctx) => {} },
};
```

`ctx` = `{ store, params, query, navigate, replace, back, refresh, openSheet,
openDialog, closeOverlay, toast, confirmDialog, routeKey }`.

`js/main.js` owns delegation; screens never add global listeners:

| Attribute | Handler |
|---|---|
| `data-action="x"` | global nav actions or `screen.actions.x` |
| `data-overlay-action="x"` | the open sheet's `onAction(action, element)` |
| `data-overlay-close` | closes the sheet |
| `data-form="x"` / `data-overlay-form="x"` | `screen.forms.x(form, ctx)` / sheet `onSubmit(form)` |
| `data-change-action="x"` | `screen.changes.x(element, event, ctx)` |
| `data-file-action="x"` | `screen.files.x(file, element, ctx)` |

Register a new screen in the `ROUTES` map in `main.js` and add a render case to
`tests/screens.test.mjs`.

### UI

- Use the `html` template and `raw()` only for markup you built. Never
  interpolate user text into raw HTML.
- Reuse components from `ui.js` (`button`, `chip`, `field`, `sectionHeader`,
  `emptyState`, `progressBar`, `avatar`, `txAvatar`, `txAmount`,
  `originalSmsCard`) and classes from `app.css`; copy the existing look rather
  than inventing new styles.
- Sheets/dialogs: `ctx.openSheet({ title, body, formId, actions, onSubmit,
  onAction })` or `ctx.openDialog(...)`; feedback via `ctx.toast(...)`.
- Theme follows `settings.theme` (system/light/dark) + `settings.amoled`.

## Data model (js/models.js)

Collections: `transactions`, `categories`, `budgets`, `goals`, `bills`,
`accounts`, `chat`, `settings`, `meta`.

- Transaction: amount, currency, type (`EXPENSE|INCOME|CREDIT|TRANSFER|
  INVESTMENT`), merchant, category, `dateTime` (local ISO), accountId, note,
  tags, `smsBody`/`smsSender`, reimbursement flags, source.
- Account: bankName, last4, currency, `balanceMinor`, optional
  `openingBalanceMinor` + `openingAsOf`.
- Categories are flat names; the app's subcategories import as their own names.
- Built-in categories mirror `shared/.../DefaultCategoryData.kt` (names and
  colours); emoji are a web addition.

## Imports

- **Backups**: web JSON, Android `PennyWise Backup v1.x`, iPhone `BackupPayload`.
  Encrypted (`PWENC`) exports are detected and refused with a message - do not
  silently no-op. A backup with transactions that map to none is refused and
  the existing ledger is left untouched.
- **CSV**: `parseCsv` -> auto-mapped columns -> preview -> `rowsToTransactions`.
- **SMS**: XML from SMS Backup & Restore or plain text. `smsMessagesToTransactions`
  groups by bank, marks duplicates, and keeps skipped messages with a reason.
  The import preview lets the user toggle banks; only selected, non-duplicate
  drafts are written. Re-importing backfills `smsBody` on matched rows.
- **Dedupe**: always go through `createTransactionMatcher` (`duplicates.js`) so
  preview and store agree. It matches exactly first, then within a day for SMS
  rows by message text, merchant, payee containment or a stored row without SMS.
- **Opening balances**: `accountBalance()` derives the current figure from
  `opening + signed rows since openingAsOf` when an opening is set. The prompt
  prefers a bank-stated balance, else back-solves `opening - sum(rows before)`
  so the current figure does not change. Never derive silently from 0.

## Facts worth reusing

- Design language comes from `core/designsystem` (Blue Owl palette, M3
  Expressive). Keep `tokens.css` in sync if the Android theme changes.
- The phone apps' backup schema is documented in `docs/backup-format.md`; the
  entities live in `app/src/main/java/.../data/database/entity/` and
  `shared/src/commonMain/.../data/backup/`.
- A phone-parsed SMS stores its own merchant text and timestamp, so the same
  message can look different from the web reader's output. Match on content,
  not keys.
- The demo ledger is deterministic per month (`seed.js`), useful for screenshots
  and manual checks.
- Privacy: while `settings.hideAmounts` is on, figures are masked and raw SMS
  text is hidden (it contains amounts).

## Not ported (parity boundary)

Rules, splits, loans, trips, recurring templates, insights/period review,
share studio, achievements, PDF/Excel statement import, encrypted backup
decryption, AI chat (intentionally skipped), and Android-only capabilities
(SMS inbox access, notifications, widgets, quick add, app lock, WorkManager).
See `README.md` for the full table.
