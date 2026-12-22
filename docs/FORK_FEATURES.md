# PennyWise Fork — Features, Improvements & Everyday Conveniences

> A complete, plain-language catalog of everything added, redesigned, and refined in this fork compared to the upstream **PennyWise AI** project by [sarim2000](https://github.com/sarim2000/pennywiseai-tracker).
>
> **Purpose of this document:** Keep a single, human-friendly source of truth for writing the fork's updated `README.md` (with full credit to the original developer), PR descriptions, `CHANGELOG.md` entries, and an in-app *"What's New"* overview.

---

## Attribution to Upstream

This project builds on the strong privacy-first foundation created by **sarim2000** and upstream contributors:
- On-device SMS and bank notification parsing across 170+ banks and 26+ countries
- Multi-currency Room database and Material 3 design system
- On-device Qwen 2.5 AI chat, Automatic Rules, Budgets, Goals, Loans, Subscriptions, Groups, Webhooks, and the MCP Relay / Web Dashboard

This fork dramatically expands PennyWise into a **complete personal financial advisor, privacy vault, and open-accounting ledger** while smoothing out dozens of everyday interactions so routine tasks take fewer taps.

---

## 1. Effortless Transaction Editing & Entry

### Transaction Details *Is* the Editing Screen
- **Zero Mode-Switching:** You no longer have to tap an "Edit" button, jump to a separate form, and save to fix a transaction. Every row on the receipt-style **Transaction Details** screen edits directly in place:
  - Tap the **Merchant** name to edit with smart merchant autocomplete, optional merchant alias, and a one-tap *"Apply to all from merchant"* checkbox.
  - Tap the **Amount** or **Currency** badge to adjust numbers or switch currencies using a searchable currency picker (search by code or symbol).
  - Tap the **Transaction Type** chip to change between Expense, Income, Investment, Credit, or Transfer.
  - Tap the **Category / Split** pill to pick a single category, bulk-apply it to the merchant, or split across categories.
  - Tap **Date & Time** for a streamlined picker with a *"Keep Date →"* shortcut straight to time selection.
  - Tap **Account** (or **From → To** chips on Transfers), **Tags**, **Notes**, **Reference / UTR**, **Receipt**, or **Location** directly in place.
  - **One-Tap Toggles:** Toggle **Recurring vs. One-time** status, **Personal vs. Business** classification, and **Exclude from analytics** right on the screen.
- **Session-Level `UNDO` Pill:** Changed your mind after several taps? An **UNDO** pill in the top bar restores the transaction's original fields, tags, splits, receipt, and account balances from when you opened the screen.
- **Smart Type-Change Safeguards:** Switching a transaction's type checks whether its current category (or split categories) fits the new type—guiding you smoothly into picking a valid category or setting up Transfer accounts, and safely canceling the type change if you back out.

### Redesigned Transaction & Subscription Entry
- **Unified Receipt-Style Entry:** Adding a manual transaction mirrors the clean Transaction Details layout—complete with underlined merchant input, auto-sizing amount field, currency dropdown, inline notes/reference, tags, receipt attachment, location, group selector, and *"Mark as loan"* support.
- **Smart Auto-Defaults:**
  - Automatically suggests past merchants as you type and **auto-selects that merchant's usual category**.
  - Automatically ensures a default **Cash** account exists and selects it when no account is specified.
  - Automatically tags new expenses/credits with their category's `#Needs` or `#Wants` default.
  - Automatically captures current GPS location on open if location permission is already granted.
- **Accidental-Exit Guard:** If you've entered unsaved changes and press Back, a clear confirmation prompt prevents losing your entry by mistake.
- **Dedicated Add Subscription Screen:** Tapping to add a subscription opens a focused screen tailored specifically for recurring bills (also reachable directly from the Home Subscriptions card when empty).

### Faster List Actions & Cleaner Cards
- **Swipe or Tap to Categorize Anywhere:** Swipe left on a transaction—or tap its category icon directly—in the Transactions list or Home Recent Transactions to open the **Quick Category Picker**.
- **Bulk Merchant Re-Categorization:** The Quick Category Picker includes an *"Auto-apply to all transactions from [merchant]"* toggle that updates existing rows and teaches PennyWise for future SMS.
- **Split from Anywhere:** The Quick Category Picker includes a **Split** button right inside the category grid, and **all 5 transaction types** (including Income, Investment, Credit, and Transfer) can now be split. Splitting initializes with a convenient 50/50 split and can even compute the parent amount from your split lines if starting from zero.
- **Cleaner Visual Design:**
  - Transaction Details hero cards gently tint with the category's color (plus a subtle dark-mode ambient glow).
  - Analytics-excluded rows dim cleanly so you can spot them at a glance.
  - Transaction lists show clean dates (without cluttered timestamps) and color-coded amounts without noisy `+`/`-` prefix clutter.

---

## 2. Refunds, Reimbursements & Transaction Linking

- **Link Refunds & Reimbursements:** Link any Expense or Credit transaction to one or more Income transactions (for example, a friend paying you back, an office reimbursement, or a store refund)—even across different currencies.
- **Exact Per-Link Offsets:** Specify the exact amount offset on both the expense and the income side (with smart suggested defaults based on remaining unlinked amounts).
- **Automatic Net Totals Everywhere:** Linked expenses automatically show their **net out-of-pocket cost** (with an *"Original X · N linked"* badge) across transaction lists, totals, Home cards, Analytics charts, On-Device AI, and the Web Dashboard. Category splits also scale down proportionally when partially refunded.
- **Reimbursement Earnings:** If reimbursements exceed what you originally spent, the surplus is highlighted in green as **Reimbursement Earnings** and counted accurately as Income instead of vanishing.
- **Thoughtful Link Picker:** Defaults to showing transactions dated *on or after* the selected transaction (since refunds usually follow purchases), with a one-tap toggle to switch to *past* transactions, while hiding deleted or already fully-allocated entries.
- **Reimbursable Tracking & Custom-Time Daily Reminders:** Mark any Expense or Credit as reimbursable from the hero card's **+ Mark as reimbursable** action — both while adding a transaction manually (prompts *"Enter amount of transaction first"* if empty) and on Transaction Details (allowed even on frozen rows). Set an expected amount (capped at and automatically clamped if the transaction total decreases), settlement date & time (defaulting to 7 days out at the **transaction's own time of day**), and optional daily reminders at that exact time (checkbox reflects the chosen time dynamically, e.g., *"Send daily 2:59 PM reminders"*). The hero card shows the remaining expected amount (minus linked offsets) or *"Fully reimbursed"*; tapping it opens the top-aligned editor without keyboard overlap. Per-transaction reminders run via `ReimbursableReminderWorker` from 3 days before through overdue while remaining > 0, with a dismissible notification whose body and **Postpone** button open the dialog directly (no auto-select or keyboard pop-up). Tracking and reminders never alter totals, budgets, analytics, or Financial Brain until an actual `TransactionLinkEntity` is linked.

---

## 3. Needs vs. Wants, Investment Categories & Rich Tagging

- **Built-In Needs & Wants System:** Every Expense and Credit transaction is classified under `#Needs` or `#Wants` (mutually exclusive—never both). Categories carry a configurable default tag (`Needs` or `Wants`) and existing transactions are automatically tagged on upgrade.
- **First-Class Investment Tracking:** Added **Investment** as a full category type alongside Expense and Income, complete with a dedicated **Investments** section on the Categories screen and 9 built-in sub-categories:
  - *Mutual Funds, Crypto, Fixed Deposits, Direct Stocks, Sovereign Gold Bonds, Corporate Bonds, Real Estate, F&O,* and *PPF/NSC/NPS*.
- **4 New Income Categories:** Added *Interest, Refund, Reimbursement,* and *Rewards* out of the box.
- **Polished Tag & Category Editors:** `#Needs` and `#Wants` appear as clear, color-coded classification chips separated from custom `#tags` in the Tag Editor, and Category creation features an emoji quick-pick palette with live color-contrast preview.
- **Transaction Tags Review:** Scheduled 12:00 AM reminders (*Past Day* default, *Past Week* on Mondays, or *Past Month* on the 1st) and an on-demand **Transaction Tags Review** screen under **Settings → Accounts & Categories** let you quickly verify transactions that automatically received their category's default `#Needs`/`#Wants` tag (skipping full manual entries and transactions explicitly tagged by Automatic Rules). Tap any row or tag to flip between `NEEDS` and `WANTS`, use **UNDO** / **SAVE** (or **Mark Reviewed** when unchanged), or press Back to discard drafts without marking transactions reviewed. The persistent notification also offers **Mark all as reviewed** and **Dismiss** actions.

### Smarter Rules Engine
- **6 New Rule Fields:** Rules can now match and/or automate **Location** (match within `50 m`, `200 m`, `500 m`, or `1 km` of a map pin, or set/clear location), **Reference / UTR**, **Recurring status**, **Exclude from Analytics**, **Currency**, and **SMS Sender**—plus **Account** can now be set as an action, not just a condition.
- **Easier Rule Creation & Safer Batch Runs:** Category, Merchant, Bank, and Tag fields offer smart autocomplete suggestions; picking a transaction type hides incompatible categories automatically; rules can match stored SMS text even when re-running on past transactions; and batch dry-run previews clearly list every pending change before applying.

---

## 4. Transaction Geolocation & Interactive Map Picker

- **Optional Auto-Location Capture:** Enable *"Record Transaction Location"* in SMS & Tracking settings to save where purchases happen when bank SMS arrive (with background location) or when adding transactions manually.
- **Pick on Map (OpenStreetMap):** Tap **Pick on Map** to drop or drag a pin on an interactive OpenStreetMap sheet right inside the app.
- **Flexible Location Input:** Attach your current GPS coordinates in one tap, paste raw coordinates (`lat, lng`), or paste Google Maps / OpenStreetMap links—and open saved locations directly in Google Maps.

---

## 5. Financial Brain & *"Can I Buy This?"* (On-Device Advisor)

A complete, offline financial planning brain built directly into PennyWise—**zero user financial data ever leaves your phone**:

- **5 Research-Backed Budgeting Models:**
  1. **Auto-Adaptive (Default):** Dynamically tunes your Needs / Wants / Investments split from your **city's cost of living** (bundled world city database + optional public COLI lookup), **your age** (Life-Cycle Hypothesis), and **PPP-adjusted income** (smooth Engel's Law curve) with a minimum 12% investment floor.
  2. **50 / 20 / 30 Aggressive Wealth / FIRE**
  3. **60 / 20 / 20 (The 60% Solution)**
  4. **55 / 25 / 20 (Conscious Spending Plan)**
  5. **50 / 30 / 20 (Balanced Classic)**
- **Continuous Wants Wallet & Debt Coach:** Unused monthly Wants allowance rolls over (up to a 30-month cap before sweeping excess into Investments). Overspending creates transparent **Wants Debt** without hiding behind month-end resets—activating a **Wants Debt Recovery Coach** that shows your payoff ETA, recommended monthly cap, and top Want drivers.
- **7-Month Emergency Runway & Bill Reservation:** Tracks your liquid cash against a 7-month essential expense runway and automatically reserves **upcoming unpaid bills remaining this month** so you don't accidentally spend rent or utility money.
- **Sinking Funds (Big Irregular Expenses):** Break infrequent costs (e.g., a ₹60,000 laptop every 36 months = ₹1,667/mo) into Needs or Wants monthly reserves directly inside Financial Brain—with a one-tap *"+ Plan as Sinking Fund"* option right on purchase checks.
- **4 Smart *"Can I Buy This?"* Checks:**
  - **Something else (Discretionary Want):** Dual-gate check requiring *both* sufficient Wants Wallet balance and free cash above your 7-month Emergency Runway—plus shows **Work-Days Cost** so you see how many days of work an item equals.
  - **Essential item:** Skips the Wants Wallet gate and checks only your Emergency Runway (warning if dipping below 7 months and blocking below a 3-month critical redline).
  - **Vehicle (`20-4-10` Rule):** Checks 20% down payment, 4-year max loan tenure, and ≤10% of monthly income for EMI + upkeep, plus reports your max safe vehicle price.
  - **Home (`30-30-3` Rule):** Checks ≤3× annual income price, ≤30% monthly income EMI, and 30% upfront cash buffer without touching your 7-month runway, plus reports your max safe property budget.
- **Interactive Compromises & Target-Month Reverse Solver:** On Want purchases, toggle a *70/30 savings compromise*, drag a *Monthly Wants Cut* slider to see instant wait-time reductions, or pick a **target month** and let the solver compute the exact monthly Wants cut (or extra cash) needed to unlock it.
- **24-Month Habit Check, Idle Cash & Wealth Compass:**
  - Trailing 24-month baseline that automatically smooths isolated one-time spikes while keeping recurring essentials in full.
  - **Idle Cash** indicator showing unallocated cash sitting above your Emergency Runway, bills, and Wants Wallet.
  - **Wealth & Retirement Compass:** `100 − Age` equity/debt split, `25×–30×` Financial Freedom corpus targets, and flat vs. 10% step-up SIP timelines.
- **Home Card, Setup Nudges & Smart Alerts:** Live Home card with quick setup/pause states, cash-freshness checks, and configurable critical & advisory alerts (runway redline, Wants debt breach, mid-month pacing, idle cash, and positive milestones).

---

## 6. Smarter Analytics & Filtering

- **Scrollable Trends Bar Chart + Overlay Lines:** Replaced the static bar chart with a horizontally scrollable chart supporting **Weekly, Monthly, Quarterly, and Yearly** views, compact value labels (`K`, `L`, `Cr`, `M`), tap-to-inspect period summaries, and overlay trend lines for comparing Income, Expenses, Investments, Credit, Spending, and Transfers.
- **Cumulative Running Total Graph:** Added a dedicated **Cumulative** line graph section directly below Trends that tracks your all-time running total across individual transactions (carrying over prior history into narrower timeframes) while respecting all active Analytics filters and Privacy Lock rules.
- **Zoomable & Touch-Inspectable Line Charts:** Upgraded `BalanceChart` (used in Analytics Trends, Analytics Cumulative, and Account Balance Trends) with pinch-to-zoom, separate `+`/`-`/`Reset` controls, full-width horizontal-scrolling legends/inspection pills with overflow indicators and vertical amount alignment, and tap/scrub inspection showing the exact formatted amount and timestamp/date.
- **Bar-to-Transactions Drill-Down:** Tap any bar in Trends and hit **"Show Transactions"** to jump straight to the matching filtered transactions (pressing Back returns seamlessly to Analytics).
- **Smart Auto-Adjusting Time Period & Granularity:** Switching to a coarser granularity (e.g., Monthly or Yearly) automatically widens a narrow period (like This Month → Current FY / All Time) so you never get stuck staring at a 1-bar chart—and picking a narrow period steps granularity down automatically.
- **Multi-Series Line Chart:** Selecting multiple types (or All) plots each type simultaneously as its own colored trend line.
- **Multi-Select Filters & *"Set as Default"*:** Filter Transactions and Analytics by multiple types, categories, tags, and accounts at once (plus grouping in Analytics via `By category` / `By merchant` / `By account` / `By tag` / `By day of week`). Incompatible categories prune automatically when switching types, and whenever your filters or grouping differ from your saved defaults, **"Clear"** resets to defaults and a green **"Set as Default"** chip saves your preferred starting view (plus a **"Set Default"** button for Trends granularity).
- **Last Financial Year (`Last FY`) Period:** Added April–March previous financial year filtering across both Android and iOS.
- **Redesigned Compact Totals Card:** Stacked single-line currency breakdown eliminates cramped horizontal scrolling, paired with a quick currency switcher pill.
- **Cleaner Chart Surface:** Removed the cluttered Heatmap view in favor of focused Line and Scrollable Bar Trends.

---

## 7. Accounts, Home & Onboarding Refinements

- **Tracking-Only Accounts:** A middle ground between active and Ignored accounts. Mark an account as **Tracking-Only** to keep recording its SMS transactions for auditing while excluding it from Home balances, Analytics, manual entry pickers, and AI totals.
- **Customizable Home Layout:** *Spent This Month* (omitting total balance disclosure when collapsed so balances stay hidden until expanded) and *Financial Brain* are now full sections you can reorder or toggle in Home customization (with *Financial Brain* and *Safe to spend* placed right after *Recent Transactions* by default), plus a dismissible top-of-Home reminder banner pointing to the `⋯` → **Edit home screen** menu; empty Subscriptions still appear as an inviting tap-to-add card.
- **Consistent In-App Dark & AMOLED Theme Everywhere:** Replaced system-only dark checks across Home cards, Analytics, Account Details, Groups, Loans, Subscriptions, FAQ, and Appearance so overriding Light/Dark/AMOLED inside the app applies uniformly to every card and screen.
- **Streamlined Onboarding & Home Customization:** Removed the unnecessary Profile Name/Avatar and empty "You're all set!" steps during onboarding (showing 3 dynamic dots by default, expanding only when SMS scan / account setup applies; also updated Greeting Card to feature the clean **Pennywise-AI** identity and logo), and added a final **Customize Your Home Screen** step so new users can choose and reorder Home sections right away.

---

## 8. Privacy, Security & Anti-Theft Protection

- **Lock Sensitive Data:** Hide **Income, Investments, Account Balances, Account Details, and Data & Backup** behind authentication while keeping day-to-day spending visible at a glance.
  - **15-Second Auto-Relock:** Leaving the app for 15 seconds automatically re-locks sensitive data and backup access.
  - **Quick Lock Shortcut:** Tap the lock icon on Home, Transactions, Analytics, AI Chat, or Entry screens to lock/unlock—or **long-press** it to jump straight to and highlight Security settings.
- **Custom 4–6 Digit App PIN:** Set an app-specific PIN independent of your phone's screen lock, hardware-encrypted via Android Keystore with a 30-second lockout after 5 failed attempts.
- **Anti-Theft & Shake Lock:** One-way instant lock triggered by a sudden snatch movement or phone shake (with **Sensitive** or **Standard** motion detection and dual haptic pulse)—instantly hiding sensitive figures without ever unlocking via motion.
- **Hardened Data Gates:** Authentication is required on initial SMS scanning, before disabling App Lock, before exporting/importing/configuring backups, and before **Delete All Data** (which now performs a complete clean wipe of all tables, rules, profiles, and settings with anti-paste `"DELETE"` typing protection).

---

## 9. Backups, Cloud Sync & Beancount Accounting

- **PennyWise Backup v2.0 (AES-256-GCM Encrypted):** Optional passphrase encryption protects complete backups that now preserve transaction links, locations, webhook profiles, Financial Brain profiles & sinking funds, default filters, and security preferences. Set a saved passphrase once or choose per export. Importer also decrypts upstream `PWENC` backups and translates upstream `refund_links` into cross-currency transaction links, while scheduled primary folder backups automatically keep the last 3 copies (`PennyWise_Backup.pennywisebackup` + 2 dated `PennyWise_Backup_auto_*` archives, never leaving plain copies alongside encrypted ones).
- **Beancount Plain-Text Double-Entry Ledger:**
  - **Export:** Generate human-readable `.bean` ledgers (with Needs/Wants account paths, goals, balances, linked reimbursement receivables, and excluded-transaction markers)—plain text, **OpenPGP `.bean.gpg` encrypted**, or bundled `.zip` with receipt images.
  - **Interactive Import & Review:** Pick any `.bean` or `.bean.gpg` file (auto-detected right from *Import Data*) to preview **New**, **To Update**, and **Unchanged** entries with field-level diff expansion, bulk toggles, and smart 3-tier deduplication before committing.
- **Google Drive Sync (No Google Play Services Required):** Connect via browser OAuth2 + PKCE—works cleanly on **GrapheneOS, CalyxOS, and de-googled Android**—with optional custom Google OAuth Client ID support and one-tap upload from the Save Backup sheet.
- **Automated Backup Profiles:** Configure multiple independent scheduled backups with **Daily, Weekly, Monthly, Quarterly, or custom 5-field Cron** schedules, targeting local folders or Google Drive, with automatic retention pruning, **Run Now / Run All** triggers, and failure notifications.
- **Expanded 19-Column CSV Export & Smarter CSV Import:** Exports sequential IDs, Recurring/One-time status, Personal/Business classification, tags, groups, goals, split breakdown, and linked transaction offsets—with optional AES-256 password-protected `.zip` packaging. CSV import also recognizes Recurring status, Personal/Business classification, SMS body, and split-formatted categories.

---

## 10. Power-User Tools, Alerts, AI & Expressive UI

- **Demo Mode:** One-tap toggle in the Home overflow menu switches the app into an isolated mock sandbox (complete with 12 months of realistic history so Analytics and Financial Brain work out of the box) and requires unlock to exit.
- **External Automation (Tasker / MacroDroid):** Enable broadcast intents in Data & Backup to **Create, Edit, or Delete** transactions automatically from external automation apps, protected by an optional Secret Key and documented in a built-in **Automation Guide** screen.
- **Proactive Budget & Goal Alerts:**
  - **Budget Threshold Alerts:** Instant notifications when spending crosses your chosen safe budget level (`50%`–`95%`, default `80%`) or exceeds `100%`.
  - **Monthly Goal Progress:** Automatic Day-1 summary telling you how many savings goals are on track or behind pace.
- **Reliable SMS Sync & Permission Flow:** Empty databases automatically run a full SMS rescan, and SMS/location permission prompts explain clearly how to enable access in App Settings when needed.
- **AI Chat & MCP / Web Dashboard Updates:**
  - **Multi-Model Local AI Chat Assistant (`Local AI Chat`):** Choose between **Qwen2.5-1.5B-Instruct** (`1,524 MB`), **Qwen3-0.6B** (`585 MB`), and **Gemma 3 1B-IT** (`557 MB`) in Settings → AI Features (each with download size, one-line accuracy/resource trade-off summary, HTTP Range pause/resume without deleting partial downloads on Cancel, a persistent foreground download notification with Cancel & tap-to-open AI Features, and no fragile SHA-256 checksum gate). Use the compact **model switcher** dropdown beside **Clear Chat** directly under the **Local AI Chat** header to switch models without losing history, enjoy proper Markdown & HTML-tag rendering in AI responses, and benefit from the **Chat** tab being enabled by default with a one-time **Experimental AI** notice on first visit (hideable anytime in Settings → Appearance → Bottom Bar). On-device AI Chat also tracks **Investments**, strictly enforces **Lock Sensitive Data** in both standard and Demo Mode, and isolates Demo Mode conversations.
  - **AI Access Safeguards, Write Modes & Reviewed Proposals:** Opening **Connect Claude / ChatGPT** presents a mandatory **AI Caution** dialog reminding you that while your transaction database is stored locally and the app is 100% open source, connecting an online AI assistant shares queried summaries with that provider (tap **Accept** to continue, or **Decline** / Back to leave). Session durations are **5, 15, and 30 minutes**, and self-hosted Node/SQLite relay configuration is tucked under **Custom relay server (Advanced · Experts Only)**. External AI Access (MCP, 21 read + write tools) lets you choose between **Review & Approve Proposals** (default — AI stages proposed category/alias/transaction/rule/budget/goal batches on-phone with notifications and **Approve / Decline** buttons), **Direct Auto-Apply**, or **Read-only**, while enforcing Demo Mode isolation, Freeze Period immutability, `NEEDS`/`WANTS` mandatory tag sync, duplicate filtering, and no Pro paywall lockouts.
- **Expressive Bento Settings, About & Navigation Polish:**
  - Redesigned Settings hub with an instant **Search settings** bar (above Quick Toggles — searches every setting title, section, and synonym keywords, jumping straight to and highlighting the matched row), a **Quick Toggles** bar (one-tap Light → Dark → AMOLED cycler + Lock Data, with long-press shortcuts straight to **Appearance** and **Security**), rotating geometric watermarks, and colorful spring-animated Bento cards, quick Settings shortcuts on Transactions and Analytics, and a collapsible-chapter **Help & Guide** screen (all chapters collapsed by default and auto-expanding on search, with direct buttons for [Financial Brain Math](FINANCIAL_BRAIN_GUIDE.md) and [Automation Guide](AUTOMATION_GUIDE.md)).
  - Updated **About Autocent** (with the interactive 3D Privacy Coin emblem, direct **What's New** entry, flexible voluntary support prompt, **Upstream Base** version/commit diagnostic sourced from `scripts/upstream_sync_state.json`, and streamlined version/build/SDK diagnostics) and **Who Made This?** story screen (4 clean chapter cards with no `Part 01` pills), plus updated default Appearance settings (**Forest** cover header style and standard bottom navigation enabled by default, auto-hiding smoothly when the keyboard opens).
  - **Background Persistence & Transaction Polish:** Re-arms scheduled backups, reminders, email/webhook sync, IMAP IDLE fallback, and widget refreshes automatically on device reboot (`BOOT_COMPLETED`); allows connecting Google OAuth 2.0 (for Drive/Gmail) and IMAP + App Password simultaneously across separate accounts, shows an inline IMAP verification loader, displays Email Bridge save confirmations as Toasts, and opens Android battery optimization settings properly; swipe-left type editing works on split rows and prompts for a valid category (or Transfer setup) before committing incompatible type switches; `Credit` transactions use Expense categories (with an FAQ explanation); `Transfer` entries omit category prompts and display `SwapHoriz` badges in lists; and category/split pickers use unified circular split badges and clearer contrasting colors (**Travel** ochre yellow, **Personal Care** deep pink, **Education** light blue).
  - **Linked Duplicate Detection, Beancount Round-Trip & Email Support Indicator:** Genuine repeated SMS with identical wording are never silently merged away (rescan matches `±1 min` 1-to-1 against `Telephony.Sms.Inbox`, while Email ↔ SMS pairs apply a cross-channel partner safeguard, and email timestamps always follow arrival time first with body dates only as a last resort). Email fetching and parsing run concurrently (`8+` workers) for faster syncs. Parsed duplicates across SMS, Email, Notification, and UPI are saved as non-counted linked records behind the winning card (SMS automatically takes priority over Email even if Email arrives first, indicated with a subtle `+N` badge at the top-left corner of the row) and exported to Beancount (from both Settings and Transactions exports) as posting-free `custom "pennywise-duplicate-transaction"` directives using `sender` and `body` metadata so Fava totals stay untouched while re-importing into PennyWise restores linked duplicate records accurately. Open **"See X Duplicate(s)"** from the compact peeping tab directly beneath the transaction summary card (directly opening the duplicate when there is one, or listing all of them when there are multiple) to inspect, edit, delete, tap **"Promote as Main"** to swap which message is the real transaction, or tap **"Mark as Non-Duplicate"** to unlink both into two separate real transactions; on any real transaction you can also choose **"Merge Duplicates"** from the 3-dot menu to pick another matching same-amount/same-type transaction (even one with its own `"+X dup"` cluster) and cascade it as a duplicate under the current one. Duplicate records lock **Exclude from analytics** ON, stay excluded from all AI chats and MCP tools, and `"Show original email"` renders HTML cleanly when raw HTML appears; all duplicate links and clusters are also preserved across `.pennywisebackup` exports and restores, Demo Mode showcases every transaction type/category/link/loan/budget/goal/duplicate cluster, and smart cross-channel matching runs automatically without interrupting popups. The old **Duplicate** action is renamed **"Create copy"** with cursor placed at the end of the amount box. **Email Sync** also displays an expandable **Supported Email Banks** card showing dynamically numbered registered banks (`1. HDFC Bank`, etc.).
  - **Freeze Periods & Immutable History:** Configure multiple named **Freeze Periods** (each with an exact start date & time, end date & time, and quick enable/disable switch) under **Settings → SMS & Email Tracking → Freeze Periods**. Any transaction covered by an active Freeze Period or marked frozen cannot be inserted into, edited, demoted, unlinked/promoted, modified by rules/imports, wiped by Force Resync, or deleted across SMS/email/notification syncs and in-app actions—and all Freeze Periods and frozen flags are preserved across `.pennywisebackup` exports and restores.
  - **Upstream-Synced Conveniences & Unified Check-up (Compact UI Preserved):** Inline **Amount Keyboard Calculator Bar** (`+ − × ÷ = ✓` over the number pad when typing amounts in entry, details edit, and QuickAdd); lightweight **Appearance** controls for **UI Density** (`Compact` default vs `Relaxed`), **Google Sans Flex** typography, and **Motion & Polish** (Odometer digit roll + Circular Theme Reveal transitions); **PDF Receipts** with interactive preview and 50 MB backup receipt cap; **Trips** auto-collection + exclusions, **Bounded Budget Rollover**, **Last Working Day** cycles, **Card Bills in Safe-to-Spend**, **Teach SMS & Email Templates**, **Learned Merchant Categories**, **Next Bills Widget**, and M3 Expressive privacy-aware home screen widgets. **Check-up** (at the bottom of **SMS & Email Tracking**, above the deduplication notice) covers **SMS**, **Bank app notifications**, and **Email access** (optional unless Email Tracking is turned on), plus separate **SMS** and **Email** **Last scan** diagnostics (running incremental sync for Email) and combined **Not imported** review linking to **Unrecognized SMS or Email**. **Unrecognized SMS or Email** removes external bug reporting/URLs and **Show Reported**, displays unrecognized financial emails with **Email Name**, **Email ID**, and **Teach** support, and provides a **Scan all emails** action to inspect inbox emails from any sender across the configured **Email Scan Period**.
