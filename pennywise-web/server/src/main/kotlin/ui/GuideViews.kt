package com.example.ui

import com.example.ui.BrandConfig
import com.example.ui.SharedComponents.commonHead
import com.example.ui.SharedComponents.commonStyles
import com.example.ui.SharedComponents.siteFooter
import com.example.ui.SharedComponents.siteHeader
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.html.*
import io.ktor.server.response.*
import kotlinx.html.*
import kotlinx.html.stream.createHTML
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put

/**
 * The user guide, structured like a help centre:
 *  - /               hub (also reachable at /guide): search, popular guides, guides grouped by area as cards.
 *  - /guide/{slug}   one task per page: step-by-step player, "good to know", prev/next.
 *
 * `?app=1` is app mode, used when the Android app opens the guide: bare header,
 * links to other site pages become plain text, and guide-to-guide links keep `?app=1`.
 *
 * Every guide is a [Guide] below; the hub, the pages, search and the sitemap are all
 * generated from that one list. Screenshots live in static/guide/ and were taken on an
 * emulator with made-up demo data (no real SMS, names or numbers). Tap-marker positions
 * ([Step.x]/[Step.y], percent of the 540×1145 shot) must be re-checked if a shot is retaken.
 */
object GuideViews {

    private class Step(val shot: String, val title: String, val text: String, val x: Int? = null, val y: Int? = null)

    private class Guide(
        val slug: String,
        val group: String,
        val title: String,
        val intro: String,
        val steps: List<Step>,
        val keywords: String = "",
        /** Screenshot for the hub card's preview, when the first step's top half is empty. */
        val cover: String? = null,
        /** [app] is true in app mode (see the class doc). */
        val details: FlowContent.(app: Boolean) -> Unit,
    )

    private val groups = listOf(
        "Get started",
        "Everyday",
        "Plan ahead",
        "Organise",
        "Email & tracking",
        "Privacy & safety",
        "Your data"
    )

    private val guides: List<Guide> = listOf(
        // ── Get started ────────────────────────────────────────────────────────
        Guide(
            "set-up", "Get started", "Set up ${BrandConfig.APP_NAME}",
            "Allow SMS, Email, or notification access and build your history from the bank alerts already on your phone.",
            listOf(
                Step("onboarding-welcome", "Choose language & currency", "Tap Get Started after confirming your display language and default currency."),
                Step("onboarding-permissions", "Enable automatic detection", "Choose SMS Detection, Email Sync, or App Notification Tracking. You can skip any source you do not need."),
                Step("onboarding-scan", "Scan your history", "${BrandConfig.APP_NAME} scans the bank SMS and synced emails already on your phone to create transactions and accounts automatically."),
                Step("onboarding-customize-home", "Customize your Home screen", "Toggle and reorder sections like Spent this month, Budgets, Recent Transactions, Financial Brain, and Safe to spend. Tap Finish."),
                Step("onboarding-account", "Pick your main account", "Choose your primary account so its balance shows prominently on Home."),
                Step("home-sync", "You're done", "New bank alerts arrive automatically. Tap the sync button any time to check right now."),
            ),
            "install start onboarding permission begin first customize home",
            cover = "onboarding-welcome",
        ) {
            p {
                +"${BrandConfig.APP_NAME} reads messages from 185 banks and wallets across 27 countries. Check yours on the "
                a(href = "/banks") { +"supported banks" }
                +" list."
            }
            p { +"Skipped automatic permissions? Everything still works. Add transactions by hand or try Demo Mode from the Home ⋯ menu." }
        },
        Guide(
            "find-your-way", "Get started", "Find your way around",
            "Home, the four tabs, and what each button does.",
            listOf(
                Step("home", "Home", "What you've spent this month, your balance and budgets. Tap the eye to hide amounts in public."),
                Step("home-bottom", "Keep scrolling", "Recent transactions, accounts, upcoming subscriptions, Safe to spend, and Financial Brain."),
                Step("home-sync", "The sync button", "Tap to check for new SMS. Long-press for a full rescan of every message.", 80, 83),
                Step("home", "More options", "⋯ opens Settings, Monthly recap, and Edit home screen to reorder or hide sections.", 88, 7),
                Step("monthly-recap", "Monthly recap", "A shareable card of your month. It shows counts, never amounts. Tap Share.", 50, 86),
            ),
            "home tabs navigation menu overview recap share",
        ) {
            dl(classes = "defs") {
                def("Transactions tab", "Everything ${BrandConfig.APP_NAME} has found, with search and filters.")
                def("Analytics tab", "Where your money goes, by category, merchant and account.")
                def("Chat tab", "An AI assistant that runs on your phone.")
            }
        },

        // ── Everyday ───────────────────────────────────────────────────────────
        Guide(
            "add-transaction", "Everyday", "Add a transaction yourself",
            "For cash, or a bank ${BrandConfig.APP_NAME} can't read yet.",
            listOf(
                Step("home", "Tap +", "From Home or Transactions, the + button opens the add screen.", 89, 77),
                Step("add-transaction", "Enter amount & merchant", "Type the amount (with the inline calculator bar above the keyboard), merchant, and category. Smart defaults auto-select past merchants' categories and a Cash account if needed."),
                Step("add-transaction-more", "Attach extra details", "Add bank, #Needs/#Wants or custom tags, recurring status, notes, Reference/UTR, image/PDF receipt, GPS/map location, or a group before tapping Save."),
                Step("chat-add", "Or just type it", "In the Chat tab, write “Spent 250 on Indian tea” and tap Add on the card."),
            ),
            "manual cash expense add record",
        ) {
            p { +"The Add Transaction widget and Quick Settings tile open the same form. You can also share a message from another app to ${BrandConfig.APP_NAME} and it fills the form for you." }
            h3 { +"The five types" }
            div(classes = "types") {
                type("Expense", "Money out of a bank account.")
                type("Income", "Salary, refunds, cashback.")
                type("Credit", "Card and wallet spend you pay later, kept apart so the bill isn't counted twice.")
                type("Transfer", "Between your own accounts. Not spending.")
                type("Investment", "SIPs, stocks, mutual funds.")
            }
        },
        Guide(
            "edit-transactions", "Everyday", "Find and edit transactions",
            "Search and filter, fix one, or change many at once.",
            listOf(
                Step("transactions", "Search or filter", "The Transactions tab filters by period (including Last FY), multiple accounts, types, categories, tags, and currency. Tap a row's category icon or swipe left to categorize fast.", 24, 22),
                Step("transaction-detail", "Fix one in place", "Tap a transaction to edit any field directly (merchant, amount, currency, type, category or split, date, account, tags, notes, receipt, or location). Use UNDO in the top bar to revert changes from this visit. The ⋮ menu covers Create copy, Merge Duplicates, grouping, and delete."),
                Step("quick-category-picker", "Swipe or tap to categorize fast", "From Transactions or Home, tap the category pill or swipe left to open the Quick Category Picker, toggle Auto-apply to all from that merchant, or tap Split Categories."),
                Step("split-categories", "Split any transaction type", "Split Expense, Income, Credit, Transfer, or Investment across multiple categories. Splits start 50/50 and scale automatically if refunded."),
                Step("transactions-select", "Change many at once", "Press and hold one transaction until it highlights."),
                Step("transactions-select", "Tap the rest", "Tap every other one you want. The totals card shows just your selection."),
                Step("transactions-select", "Pick an action", "The top bar changes their category, groups or deletes them. To mark a transfer, select exactly two (the money out and the money in); the transfer button then appears.", 69, 3),
            ),
            "search filter bulk select multiple edit delete recategorise duplicate tag tags note receipt photo split",
        ) {
            dl(classes = "defs") {
                def("Tags and notes", "Tap tags or notes directly in Transaction Details. Needs and Wants are mutually exclusive classification chips separate from custom tags.")
                def("Receipt photos & PDFs", "Attach a photo or PDF receipt from the gallery, camera, or files when adding or editing.")
                def("Split into categories", "Split any of the 5 transaction types across several categories from Transaction Details or the Quick Category Picker.")
                def("Refunds & linked transactions", "Link an expense or credit to one or more income entries (even across currencies) so totals reflect your net out-of-pocket cost.")
                def("Same merchant, every time", "When changing a category, toggle Apply to all to update past rows and remember it for future SMS.")
                def("Exclude from analytics", "Keeps it in your history and balance but out of spending totals.")
                def("Location & Freeze Periods", "Attach GPS or pick a pin on OpenStreetMap. Transactions inside an active Freeze Period stay locked against edits, rules, syncs, and deletes.")
            }
        },
        Guide(
            "refunds-duplicates", "Everyday", "Refunds, reimbursements & duplicates",
            "Net out refunds automatically and keep repeated SMS/email alerts neatly tucked behind the main row.",
            listOf(
                Step("transactions", "Spot linked duplicates", "When SMS, Email, Notification, or UPI alerts match, the main row shows a +N badge (SMS automatically takes priority over Email). Duplicates stay excluded from totals and AI."),
                Step("duplicates-list", "Inspect all duplicates", "Tap See Duplicate(s) beneath the summary card to see every matched SMS, Email, Notification, or UPI alert grouped behind the main row."),
                Step("duplicate-manage", "Promote or unlink", "On any duplicate row, tap Promote as Main to swap it into the ledger, or Mark as Non-Duplicate to split it back out as a separate real transaction."),
                Step("refund-linked-detail", "See net refunded totals", "Linking an Expense or Credit to one or more Income entries updates totals across lists, Analytics, AI, and the Web Dashboard."),
                Step("refund-linked-sheet", "Manage linked expenses", "Inspect, unlink, or add cross-currency refund or reimbursement links anytime from the linked sheet."),
                Step("refund-link-picker-future", "Pick future refunds or credits", "By default the picker shows dates on or after the expense, since refunds usually arrive later."),
                Step("refund-link-picker", "Switch to past transactions", "Tap the filter chip to link older expenses or credits instead."),
            ),
            "refund reimbursement link net duplicate merge promote sms email upi +1",
            cover = "transaction-detail",
        ) {
            dl(classes = "defs") {
                def("Reimbursable tracking & reminders", "Tap + Mark as reimbursable on an Expense or Credit (while adding it manually or in Transaction Details) to set the expected amount, settlement date & time (defaults to 7 days out at the transaction's time), and optional daily reminders at that same time starting 3 days before. Reminders continue while overdue, stop automatically once linked reimbursements settle it, and include a Postpone button that opens the editor directly.")
                def("Reimbursement Earnings", "If reimbursements exceed what you spent, the surplus is counted cleanly as Income instead of vanishing.")
                def("Cross-currency links", "Set the exact offset on both the expense and income side. Category splits scale down proportionally.")
                def("Create copy vs Duplicate", "The old Duplicate menu item is renamed Create copy when you intentionally want to clone a transaction.")
            }
        },
        Guide(
            "analytics", "Everyday", "See where your money goes",
            "Totals, trends, top categories and merchants for any period.",
            listOf(
                Step("analytics", "Choose a period & view totals", "Open the Analytics tab and pick a period, account, type, tag, or grouping from the chips at the top."),
                Step("analytics-trends", "Scrollable Trends & drill-down", "Inspect weekly, monthly, quarterly, or yearly overlay lines with tap-to-scrub details, and tap Show transactions to jump straight to that period's rows."),
                Step("analytics-categories", "Cumulative graph & Top Categories", "Compare your all-time Cumulative running total, then scroll to Top Categories and tap any slice to inspect its transactions."),
            ),
            "chart report spending breakdown merchant category stats",
        ) {
            p { +"Switch between a scrollable Weekly/Monthly/Quarterly/Yearly Trends bar chart (with overlay lines and bar-to-transactions drill-down), zoomable line charts, and a Cumulative running-total graph. Group by category, merchant, account, tag, or day of week, and tap Set as Default to save your preferred filters." }
        },
        Guide(
            "ai-chat", "Everyday", "Ask the AI about your spending",
            "An assistant that runs entirely on your phone. Nothing you ask leaves it.",
            listOf(
                Step("chat-download", "Download a local model", "Open Settings → AI Features and choose Qwen2.5-1.5B-Instruct (1,524 MB), Qwen3-0.6B (585 MB), or Gemma 3 1B-IT (557 MB). Downloads support HTTP Range pause/resume over Wi-Fi."),
                Step("chat-models", "Switch models anytime", "Use the compact dropdown under Local AI Chat to switch downloaded models without losing your chat history."),
                Step("chat-add", "Add by typing", "Write “got 50000 salary” or “coffee 180”. A confirm card appears; nothing is saved until you tap Add."),
                Step("chat-ask", "Ask questions", "“How much on groceries this month?” “How much did I invest this month?”"),
            ),
            "ai assistant question chat model offline",
        ) {
            p { +"It's a small model on a phone: quick totals and quick adds, not long financial advice. Older phones take a few seconds longer to reply." }
        },

        // ── Plan ahead ─────────────────────────────────────────────────────────
        Guide(
            "financial-brain", "Plan ahead", "Financial Brain & Can I buy this?",
            "An offline personal finance advisor built right in: emergency runway, Wants Wallet, sinking funds, and purchase checks.",
            listOf(
                Step("home-bottom", "Check your snapshot on Home", "The Financial Brain card summarizes your Wants Wallet, 7-month Emergency Runway, guilt-free Wants left this month, and a direct Can I buy this? button."),
                Step("finbrain-can-i-buy", "Test a purchase", "Enter an item price and pick Essential item, Something else (Want), Vehicle (20-4-10 rule), or Home (30-30-3 rule). See Work-Days Cost, runway impact, and your 24-Month Habit Check."),
                Step("finbrain-config-profile", "Set your profile & liquid cash", "In Financial Brain Configuration, enter birthdate, city cost-of-living tier (offline bundled database or optional public lookup), and liquid cash (or calculate from app data)."),
                Step("finbrain-config-models", "Choose a budgeting model", "Auto-Adaptive tunes Needs/Wants/Investments from city tier, age, and income (12% investment floor), or choose 50/20/30 FIRE, 60/20/20, 55/25/20, or 50/30/20."),
                Step("finbrain-sinking-funds", "Plan sinking funds", "Break big irregular purchases (laptop, phone, insurance, vehicle service, annual trip) into monthly reserves separate from Goals."),
                Step("finbrain-alerts", "Tune proactive alerts", "Enable or silence Critical Health alerts (runway redline, Wants debt), Mid-Month pacing, Idle Cash prompts, Positive Milestones, and the 1st-of-month scorecard."),
            ),
            "financial brain advisor can i buy this wants wallet emergency runway sinking fund 20-4-10 30-30-3 fire idle cash scorecard",
            cover = "finbrain-can-i-buy",
        ) {
            dl(classes = "defs") {
                def("Continuous Wants Wallet", "Unused Wants roll over (up to 30 months before sweeping excess to Investments). Overspending creates transparent Wants Debt with a payoff coach.")
                def("Bill reservation", "Upcoming unpaid bills remaining this month are reserved automatically so you don't spend rent or utility money.")
                def("100% offline", "All Financial Brain math runs on your phone. Only optional city cost-of-living & FX lookup uses the network when toggled on.")
            }
            p {
                +"Want every formula explained clearly? Read the "
                a(href = "${BrandConfig.REPO_URL}/blob/main/docs/FINANCIAL_BRAIN_GUIDE.md") { +"Financial Brain Math Guide on GitHub" }
                +"."
            }
        },
        Guide(
            "budgets", "Plan ahead", "Set a monthly budget",
            "Set limits by category and see what's left, with a daily allowance.",
            listOf(
                Step("budgets-setup", "Open Budgets", "From Home tap View All next to Budgets. Use Defaults starts from your own spending.", 50, 87),
                Step("budgets", "See what's left", "Each budget shows what's left this month and how much you can spend per day.", 70, 67),
                Step("budget-edit", "Adjust it", "The pencil changes the limit, colour, period, and the day your month starts."),
            ),
            "budget limit spending plan",
        ) {
            p { +"Budgets can be weekly, monthly or one-time. ⋮ → View history shows past periods; finished ones are frozen, so recategorising later doesn't rewrite them." }
            p { +"Paid on the 25th? Set "; path("Settings → Budget Cycle Start Day"); +" so months run 25th to 24th." }
        },
        Guide(
            "subscriptions", "Plan ahead", "Track subscriptions",
            "Netflix, Spotify, rent: see what's due next and the monthly total.",
            listOf(
                Step("add-subscription", "Add one", "Tap +, switch to the Subscription tab, then enter the service, amount and billing cycle."),
                Step("add-subscription", "Save it", "It now shows on Home with the next due date.", 50, 95),
                Step("subscriptions", "See them all", "Open Subscriptions from Home. ⋮ on one edits or ends it.", 86, 43),
            ),
            "netflix spotify bill renew due",
        ) {
            p { +"Subscriptions are reminders. The payment itself still comes in from your bank SMS, or add it by hand." }
        },
        Guide(
            "recurring", "Plan ahead", "Auto-add a regular cash payment",
            "For money you pay on a schedule that no SMS will report.",
            listOf(
                Step("recurring", "Open Recurring", "Settings → Recurring, then tap +.", 89, 94),
                Step("recurring-new", "Set the schedule", "Name it, enter the amount and pick the day of the month. Tap Save.", 76, 84),
                Step("recurring", "It adds itself", "On that day each month the transaction is added for you."),
            ),
            "schedule rent maid allowance automatic repeat",
        ) {
            p { +"Create as many recurring cash payments as you need." }
        },
        Guide(
            "loans", "Plan ahead", "Lent and borrowed money",
            "Track money you lend to friends and money you borrow, including partial repayments.",
            listOf(
                Step("loan-income", "Start from the payment", "Open the payment you made for them, or the money they sent you, and tap Mark as loan. No transaction yet? Add one first.", 44, 34),
                Step("loan-lent", "Lent: say who", "On money you paid out, it asks who you paid for. Enter their name and how much they owe; it can be less than the full amount.", 50, 62),
                Step("loan-borrowed", "Borrowed: say who", "On money you received, it becomes a loan you owe: “Who paid for you?” Enter the name and Confirm.", 50, 93),
                Step("loans", "See who owes whom", "Settings → Loans totals what you're owed and what you owe, person by person. Settle up clears everything with one person.", 83, 62),
                Step("loan-repay", "Record a repayment", "Open a loan and tap +. Link the transaction they paid you back with, or type the amount under Or enter manually.", 50, 93),
                Step("loan-detail", "Watch it go down", "History lists every payment. Partial repayments are fine, and the loan settles itself when it reaches zero. ⋮ settles early, changes the amount expected back, or deletes it.", 93, 3),
            ),
            "lend lent lending borrow borrowed loan split owe owes owed owing friend repay repaid repayment debt iou money back",
            cover = "loans",
        ) {
            p { +"Loans stay out of your totals: lent money isn't spending, borrowed money isn't income, and repayments aren't either, so your monthly numbers stay honest." }
            p { +"Paid back by UPI? Marking that incoming payment as a loan with the same person's name records it as a repayment automatically." }
            p { +"Settle a loan you lent for less than you're owed and the unpaid part counts as spending in the month you settle it." }
            p { +"Each loan is in one currency. There are no due dates or interest yet. Active loans also show on Home, which you can hide with Edit home screen." }
        },
        Guide(
            "groups", "Plan ahead", "Total up a trip or event",
            "Collect a holiday or a wedding under one name to see what it cost.",
            listOf(
                Step("transactions-select", "Select its transactions", "On the Transactions tab, long-press one, tap the rest, then tap the group icon.", 81, 3),
                Step("groups", "See the total", "Name the group. Settings → Transaction Groups shows each group's total."),
            ),
            "group trip wedding event project total",
        ) {
            p { +"A transaction's ⋮ menu can also add it to a group later." }
        },

        // ── Organise ───────────────────────────────────────────────────────────
        Guide(
            "categories", "Organise", "Fix wrong categories for good",
            "Correct one, then add a rule so it never happens again.",
            listOf(
                Step("transaction-detail", "Fix one transaction", "Open it and tap the category pill directly (or swipe left on the row in Transactions) to pick the right category.", 50, 45),
                Step("rules", "Open Smart Rules", "Settings → Smart Rules, then tap + to make a rule.", 89, 94),
                Step("create-rule", "Describe the rule", "Start from a template, or say “merchant contains UBER → Transportation”.", 31, 28),
                Step("categories", "Tidy your categories", "Settings → Categories adds your own and hides ones you don't use."),
            ),
            "rule categorise categorize wrong merchant automatic",
        ) {
            p { +"Rules run on every new transaction, highest priority first, and can match or set Location (50 m–1 km radius), Reference/UTR, Recurring status, Exclude from Analytics, Currency, SMS Sender, and Account. A rule's ⋮ menu previews and applies it to past transactions too." }
        },
        Guide(
            "tags-review", "Organise", "Review Needs vs Wants tags",
            "Double-check transactions that automatically inherited their category's default #Needs or #Wants tag.",
            listOf(
                Step("tags-review-settings", "Open Tags Review", "In Settings → Accounts & Categories, toggle Tags Review Reminders (12:00 AM daily/weekly/monthly) or open Transaction Tags Review anytime."),
                Step("tags-review", "Flip tags in one tap", "Tap any row or tag pill to toggle NEEDS ↔ WANTS, then tap Save or Mark Reviewed. Pressing Back discards draft changes safely."),
                Step("tags-review-why", "Why review tags?", "The same category can be a Need one day and a Want another. Full manual entries and transactions explicitly tagged by Automatic Rules are skipped automatically."),
            ),
            "needs wants tag tags review reminder classify classification investment",
            cover = "tags-review",
        ) {
            p { +"Every Expense and Credit carries exactly one mutually exclusive classification (#Needs or #Wants) that powers Financial Brain and spending breakdowns. Nine built-in Investment sub-categories (Mutual Funds, Crypto, Stocks, FDs, SGBs, Bonds, Real Estate, F&O, PPF/NSC/NPS) keep investing cleanly separate from expenses." }
        },
        Guide(
            "accounts", "Organise", "Accounts and balances",
            "Fix a balance that's off, or add cash and wallets.",
            listOf(
                Step("accounts", "Open Manage Accounts", "Settings → Manage Accounts. Tap Update Balance if a balance is off.", 30, 77),
                Step("accounts", "Add cash or a wallet", "Tap + to add an account that doesn't send SMS, like cash in hand.", 89, 95),
                Step("account-detail", "Check its history", "Tap an account on Home to see its balance trend and transactions."),
            ),
            "balance wrong cash wallet manual account credit card merge low alert business personal profile",
        ) {
            p { +"Accounts are created from your SMS, one per bank account or card. Balances update whenever a message includes one. Credit cards show their limit, outstanding and available amount." }
            p { +"Same card showing up twice under different numbers? Merge them from Manage Accounts." }
            dl(classes = "defs") {
                def("Low-balance alert", "An account's ⋮ menu sets a threshold; the account is flagged when it drops below it.")
                def("Tracking-Only & Ignored", "Mark an account Tracking-Only to record its SMS for auditing without affecting Home balances, Analytics, or AI totals, or ignore it completely.")
                def("Personal and Business", "Mark an account as Business from its ⋮ menu, then use the profile filter on Home and Transactions to see one side at a time.")
            }
        },
        Guide(
            "currencies", "Organise", "Use more than one currency",
            "Every amount keeps its currency. Rupees and dollars are never added together.",
            listOf(
                Step("settings-currency", "Turn on Unified Currency Mode", "Settings → Currency. It converts everything into one display currency for combined totals.", 85, 42),
            ),
            "currency usd dollar exchange rate foreign travel",
        ) {
            dl(classes = "defs") {
                def("Default Currency", "Used for manual entries. Choosing a Main Account sets it too.")
                def("Number Format", "Indian (1,00,000), international (100,000), or Auto per currency.")
            }
        },
        Guide(
            "personalise", "Organise", "Make it yours",
            "Theme, app lock, widgets and the rest of Settings.",
            listOf(
                Step("appearance", "Theme, colors & bottom bar", "Settings → Appearance: System, Light, Dark, or AMOLED black, Dynamic or Rose Pine colors, Normal vs Floating navigation, and customizable Bottom bar tabs (hide Chat anytime)."),
                Step("appearance-more", "Density, fonts & motion", "Pick a Cover Style, UI Density (Compact default vs Relaxed), fonts (Default, SN Pro, Google Sans Flex), Odometer digit roll animations, and Circular theme reveal."),
                Step("settings-notifications", "Notification controls", "Settings → Notifications toggles Daily summary, Monthly goal progress, Budget threshold alerts, Financial Brain Alerts, and opens system alert channels."),
            ),
            "theme dark light amoled density compact relaxed font motion odometer notifications widget webhook language contacts",
        ) {
            dl(classes = "defs") {
                def("App Lock & Privacy", "Fingerprint/face unlock or a custom 4–6 digit PIN, Lock Sensitive Data (15-second auto-relock for Income, Investments, Balances, and Backups), and one-way Anti-Theft Shake Lock.")
                def("Widgets", "Long-press your home screen → Widgets → ${BrandConfig.APP_NAME}: Add Transaction, Budget, Category Pie, Recent Transactions, Spending Summary, Goal, Goals List, Next Bills, and Tracking Check-up.")
                def("Notifications", "Each new transaction can notify you, with buttons to change its category right there.")
                def("Bank Notification Access", "Also read bank app notifications, for banks that notify instead of texting.")
                def("Contacts", "Show a contact's name instead of their UPI ID.")
                def("Language", "The app is translated by the community.")
                def("Webhooks", "Send selected transaction data to your own server.")
            }
        },

        // ── Email & tracking ───────────────────────────────────────────────────
        Guide(
            "email-sync", "Email & tracking", "Email Sync & real-time delivery",
            "Capture bank alerts sent by email when banks stop sending SMS, with automatic SMS deduplication.",
            listOf(
                Step("settings-tracking", "Open SMS & Email Tracking", "Settings → SMS & Email Tracking manages SMS capture, Scan Period, and optional Record Transaction Location."),
                Step("settings-tracking-email", "Turn on Email Tracking", "Enable Email Tracking and tap Email Sync. When both SMS and Email are enabled, ${BrandConfig.APP_NAME} deduplicates matching transactions automatically (SMS wins)."),
                Step("email-sync", "Connect your mailbox", "Check Supported Email Banks (currently HDFC Bank). Choose Google OAuth 2.0 (works alongside IMAP on separate accounts) or IMAP + App Password."),
                Step("email-sync-delivery", "Pick a delivery mode", "Choose Direct Polling + Instant Sync (lowest battery), Self-Hosted Email Bridge (24×7 watching without battery drain), or Real-Time Wake-up via ntfy."),
                Step("email-sync-imap", "Direct IMAP IDLE & resync", "For IMAP-only instant push without external servers, enable Direct IMAP IDLE (shows a persistent notification). Force Re-Sync re-checks the scan period while respecting Freeze Periods."),
            ),
            "email gmail oauth imap app password bridge ntfy idle push sync hdfc",
            cover = "email-sync",
        ) {
            p { +"Email parsing runs concurrently and uses arrival time first (falling back to body dates only when needed). You can connect Google OAuth 2.0 for Drive/Gmail and a separate IMAP account simultaneously." }
        },
        Guide(
            "check-up-unrecognized", "Email & tracking", "Tracking Check-up & Help",
            "Verify every capture source in one place and browse built-in help chapters.",
            listOf(
                Step("check-up", "Run Tracking Check-up", "Settings → SMS & Email Tracking → Check-up shows live status for SMS access, optional Bank app notifications, optional Email access, and separate SMS / Email Last scan controls."),
                Step("help-guide", "Open the built-in Help & Guide", "Settings → Help & Guide organizes every feature, privacy rule, and common gotcha into searchable collapsible chapters right inside the app."),
            ),
            "check-up checkup missing not imported unrecognized teach template help guide",
            cover = "check-up",
        ) {
            p { +"From Check-up, you can also review skipped alerts under Unrecognized SMS or Email, teach templates on-device, or scan all emails across your configured period." }
        },
        Guide(
            "location-tracking", "Email & tracking", "Purchase locations & map rules",
            "Optionally record where purchases happen and trigger Automatic Rules by map radius.",
            listOf(
                Step("settings-tracking", "Enable location capture", "Toggle Record Transaction Location in Settings → SMS & Email Tracking (uses background location only when capturing incoming SMS)."),
                Step("location-dialog", "Choose how to attach location", "In Transaction Details or Add New, tap Add Location to use current GPS coordinates, paste raw coordinates or a Maps/OpenStreetMap URL, or pick on the map."),
                Step("location-map-picker", "Drop a pin on OpenStreetMap", "Pan and zoom the interactive OpenStreetMap sheet to save an exact location pin."),
                Step("create-rule", "Automate by location", "Create a rule matching within 50 m, 200 m, 500 m, or 1 km of a map pin. Rules can also set or clear location automatically."),
            ),
            "location gps map openstreetmap pin radius rule geofence",
            cover = "settings-tracking",
        ) {
            p { +"Location tracking is completely off by default. Coordinates stay strictly inside your local database (and optional encrypted backups)." }
        },

        // ── Privacy & safety ───────────────────────────────────────────────────
        Guide(
            "privacy-lock", "Privacy & safety", "Lock sensitive data, PIN & Shake Lock",
            "Hide Income, Investments, Balances, and Backups behind authentication, with one-way Shake Lock.",
            listOf(
                Step("settings-security", "Configure Security", "Settings → Security offers App Lock, Lock Sensitive Data (hides Income, Investments, Account Balances, Account Details, and Data & Backup with 15-second auto-relock), Unlock Method (Device Lock or custom 4–6 digit App PIN), and Anti-Theft & Shake Lock."),
                Step("privacy-pin-unlock", "Unlock with your custom PIN", "Hardware-encrypted via Android Keystore, independent of your phone's screen lock, with a 30-second lockout after 5 failed attempts."),
                Step("home", "Quick-lock anytime", "Tap the lock icon in the top bar on Home, Transactions, Analytics, AI Chat, or entry screens to lock or unlock. Long-press it (or long-press the Lock Data toggle in Settings) to jump to Security settings."),
            ),
            "privacy lock sensitive data pin biometric fingerprint anti-theft shake relock hide balance income",
            cover = "settings-security",
        ) {
            dl(classes = "defs") {
                def("Custom 4–6 digit PIN", "Independent of your phone's screen lock, hardware-encrypted via Android Keystore with a 30-second lockout after 5 failed attempts.")
                def("One-way Shake Lock", "Snatch or shake detection locks sensitive figures with a dual haptic pulse. Motion never unlocks them again.")
                def("Hardened data gates", "Authentication is also required before disabling App Lock, exporting/importing backups, exiting Demo Mode, or deleting all data.")
            }
        },
        Guide(
            "freeze-periods", "Privacy & safety", "Freeze Periods (immutable history)",
            "Lock reconciled date ranges so syncs, rules, imports, and accidental taps cannot alter past records.",
            listOf(
                Step("freeze-periods", "Manage Freeze Periods", "Settings → SMS & Email Tracking → Freeze Periods lists every named date-and-time window with an instant enable/disable toggle."),
                Step("freeze-period-add", "Add a Freeze Period", "Give it an optional label, exact start date & time, exact end date & time, and enable it. Frozen transactions cannot be inserted into, edited, demoted, unlinked, modified by rules/imports, wiped by Force Resync, or deleted."),
            ),
            "freeze period immutable lock history audit reconcile force resync",
            cover = "freeze-periods",
        ) {
            p { +"All Freeze Periods and frozen flags are preserved automatically inside .autocent backups and restores." }
        },

        // ── Your data ──────────────────────────────────────────────────────────
        Guide(
            "backup", "Your data", "Back up and move to a new phone",
            "There's no cloud, so an encrypted backup file is your copy outside the phone.",
            listOf(
                Step("settings-data", "Open Data & Backup", "Settings → Data & Backup holds Export Data, Include receipts, Backup Passphrase, and Import Data."),
                Step("backup-export-format", "Choose your export format", "Pick ${BrandConfig.APP_NAME} Backup (.autocent) for a complete database restore, or Beancount Ledger (.bean / .bean.gpg) for plain-text double-entry accounting."),
                Step("backup-passphrase", "Encrypt with AES-256-GCM", "Set a saved Backup Passphrase once (or per export) to encrypt backups automatically. On a new phone, choose Import Data to restore .autocent, legacy PennyWise .pennywisebackup (incl. PWENC), or .bean/.bean.gpg files."),
            ),
            "backup restore export import transfer switch device new phone autocent pennywisebackup passphrase encrypt",
            cover = "settings-data",
        ) {
            dl(classes = "defs") {
                def("Backup formats", "Exports AES-256-GCM encrypted .autocent backups (and restores both .autocent and legacy PennyWise .pennywisebackup files), plus Beancount (.bean / .bean.gpg) and 19-column CSV.")
                def("What's preserved", "Transactions, accounts, categories, tags, rules, budgets, goals, loans, linked refunds, duplicate clusters, locations, Freeze Periods, Financial Brain profiles & sinking funds, webhooks, and security settings.")
                def("Include receipt photos", "Adds attached image & PDF receipts to the backup (50 MB receipt cap).")
                def("Delete All Data", "Complete clean wipe of all tables, rules, profiles, and settings with authentication and anti-paste DELETE confirmation.")
            }
        },
        Guide(
            "automated-backups", "Your data", "Automated backups & Google Drive",
            "Schedule hands-free backups to local folders or Google Drive, even without Google Play Services.",
            listOf(
                Step("settings-data-automation", "Open Backup Profiles or Drive", "Scroll to Automatic backup in Data & Backup. Connect Google Drive via browser OAuth2 + PKCE (works on GrapheneOS, CalyxOS, and de-googled Android) with optional custom Client ID."),
                Step("backup-profiles", "Manage multiple profiles", "Automated Backup Profiles lets you run independent local and cloud schedules, trigger Run Now / Run All, and receive failure alerts."),
                Step("backup-profile-new", "Set schedule & destination", "Pick Daily, Weekly, Monthly, Quarterly, or a custom 5-field Cron expression, choose execution time, Local Folder or Google Drive, and .autocent or .bean format."),
                Step("backup-profile-retention", "Encryption & retention", "Choose Unencrypted or Passphrase Protected (AES-256), optionally include receipts, and keep the most recent 1–50 backups with automatic pruning."),
            ),
            "automated backup profile schedule cron google drive oauth pkce grapheneos retention pruning",
            cover = "backup-profiles",
        ) {
            p { +"Scheduled backups re-arm automatically after your phone reboots (BOOT_COMPLETED). Nightly primary folder backup keeps the last 3 copies and never leaves plain files alongside encrypted ones." }
        },
        Guide(
            "beancount", "Your data", "Beancount double-entry accounting",
            "Export human-readable or OpenPGP-encrypted plain-text ledgers and import them back with field-level diff previews.",
            listOf(
                Step("backup-export-format", "Export .bean or .bean.gpg", "From Settings → Data & Backup → Export Data, pick Beancount Ledger as plain text, OpenPGP .bean.gpg, or a receipt-bundled .zip."),
                Step("export-csv", "Or export filtered rows", "From Transactions, tap Export and flip the toggle from CSV to Beancount for just the filtered set."),
            ),
            "beancount bean gpg fava openpgp double entry plain text accounting ledger",
            cover = "backup-export-format",
        ) {
            dl(classes = "defs") {
                def("Interactive import review", "Pick any .bean or .bean.gpg file in Settings → Import Data to preview New, To Update, and Unchanged entries with expandable field diffs and 3-tier deduplication before saving.")
                def("Clean Fava totals", "Linked duplicates export as posting-free custom \"autocent-duplicate-transaction\" directives (legacy \"pennywise-duplicate-transaction\" directives are still imported), keeping Fava balances accurate.")
                def("Rich metadata", "Includes Needs/Wants account paths, goals, balances, linked reimbursement receivables, and excluded-transaction markers.")
            }
        },
        Guide(
            "import-statement", "Your data", "Import a PDF statement",
            "Bring in history from Google Pay, PhonePe, Paytm, slice or ICICI Bank.",
            listOf(
                Step("settings-data", "Open Import Statement", "Settings → Data & Backup, then scroll down to Import Statement."),
                Step("import-statement", "Pick the PDF", "Tap Select PDF Statement and choose the file. Duplicates are skipped.", 50, 61),
            ),
            "pdf gpay phonepe paytm upi history import",
            cover = "import-statement",
        ) {
            p { +"Import historical transactions directly from supported PDF statements." }
        },
        Guide(
            "export", "Your data", "Export to Excel",
            "Get your transactions into Sheets or Excel as a CSV.",
            listOf(
                Step("transactions", "Filter, then tap download", "On the Transactions tab, filter to what you want, then tap the download button.", 90, 78),
                Step("export-csv", "Export", "Tap Export and share the file to Sheets, Excel or email.", 65, 70),
            ),
            "csv excel sheets spreadsheet download export",
        ) {
            p {
                path("Settings → Import Transactions (CSV)")
                +" reads an ${BrandConfig.APP_NAME} CSV back in, or any sheet with Date, Amount and Type columns."
            }
        },
        Guide(
            "ai-apps", "Your data", "Use Claude, ChatGPT or the dashboard",
            "Ask Claude or ChatGPT about your spending, or see it on a computer. Your data is stored only on your phone; each answer is sent to the app that asked.",
            listOf(
                Step("settings-ai", "Open AI access", "Settings → AI Features, then scroll down to Connect Claude / ChatGPT."),
                Step("ai-access", "Start an AI session", "Accept the AI Caution notice, then pick 5, 15 or 30 minutes (or tap the ${BrandConfig.APP_NAME} AI tile in Quick Settings). AI apps can only reach your phone while a session is on.", 43, 49),
                Step("ai-pairing-code", "Connect Claude or ChatGPT", "In Claude or ChatGPT, add a custom connector with the URL shown. When it asks you to sign in, tap Get pairing code and enter the 6 digits.", 22, 63),
                Step("ai-pairing-code", "Or open the dashboard", "On a computer, open the dashboard address shown, click Connect to my phone and enter a pairing code.", 35, 95),
            ),
            "claude chatgpt mcp connector dashboard computer laptop desktop browser web pairing code session relay",
            cover = "ai-access",
        ) {
            dl(classes = "defs") {
                def("What they can read", "Transactions (including net amounts after reimbursements), account balances, subscriptions, budgets, goals, and loans. Never SMS text, full account numbers, or notes.")
                def("Write modes & proposals", "The web dashboard is always read-only. For connected AI apps, choose Review & Approve Proposals (the default, where you approve batches on your phone), Direct Auto-Apply, or Read-only.")
                def("Connected apps", "Further down the same screen. Disconnect any app there.")
                def("Where answers go", "Questions and answers pass through ${BrandConfig.APP_NAME}'s relay, which never stores or logs them; it keeps only a random ID for your phone and the list of connected apps. The AI app's provider, for example Anthropic or OpenAI, sees the answers it receives.")
                def("Your own relay", "For full control, run the open-source relay yourself and enter its address under Use your own relay.")
            }
        },
        Guide(
            "demo-automation", "Your data", "Demo Mode & external automation",
            "Explore every feature safely in an isolated sandbox, or automate entries from Tasker and MacroDroid.",
            listOf(
                Step("home", "Try Demo Mode", "Open Home ⋯ → Demo Mode to switch into an isolated mock dataset with 12 months of history (covering loans, duplicates, refunds, Financial Brain, budgets, and goals). Exiting requires unlocking."),
                Step("settings-data-automation", "Enable external automation", "Under Settings → Data & Backup → External Automation, turn on Allow external automation so Tasker or MacroDroid can send Create, Edit, or Delete intents. Add a Secret Key to block other apps."),
            ),
            "demo mode sandbox mock tasker macrodroid broadcast intent automation secret key",
            cover = "settings-data-automation",
        ) {
            p {
                +"Open the built-in Automation Guide right under External Automation, or read the full "
                a(href = "${BrandConfig.REPO_URL}/blob/main/docs/AUTOMATION_GUIDE.md") { +"External Automation Guide on GitHub" }
                +" for MacroDroid, Tasker, and ADB examples. Demo Mode never touches your real database or leaks real rows into AI chats."
            }
        },
    )

    private class Faq(val q: String, val k: String, val a: P.() -> Unit)

    private val faqs = listOf(
        Faq("My bank's SMS aren't being picked up.", "detect detected not working unsupported bank missing parse") {
            +"Check your bank is on the "
            a(href = "/banks") { +"supported banks" }
            +" list and SMS permission is on. Paste one message into the "
            a(href = "/tools/parse") { +"SMS parser" }
            +" to see if it's read. If not, teach it directly from "
            path("Settings → SMS & Email Tracking → Check-up → Unrecognized SMS or Email")
            +" or open a GitHub issue with the message (hide your account number): "
            a(href = BrandConfig.UPSTREAM_ISSUES_URL, target = "_blank") {
                attributes["rel"] = "noopener noreferrer"
                +"${BrandConfig.UPSTREAM_NAME} issues"
            }
            +" for SMS parsers, or "
            a(href = BrandConfig.ISSUES_URL, target = "_blank") {
                attributes["rel"] = "noopener noreferrer"
                +"${BrandConfig.APP_NAME} issues"
            }
            +" for Email parsers."
        },
        Faq("Older transactions are missing.", "old history scan rescan past") {
            +"Set "
            path("Settings → SMS Scan Period")
            +" to All Time, then long-press the sync button for a full rescan. ${BrandConfig.APP_NAME} can only see SMS still on your phone (and Freeze Periods protect covered dates from Force Resync)."
        },
        Faq("A transaction shows up twice.", "duplicate double twice repeated sms email") {
            +"When SMS, Email, Notification, or UPI alerts match, duplicates are stored behind the main row with a +N badge (SMS takes priority over Email) and excluded from totals and AI. Tap See Duplicates under the summary card to Promote as Main or Mark as Non-Duplicate, or use ⋮ → Merge Duplicates."
        },
        Faq("Why can't I edit, rule-update, or delete a transaction?", "freeze period locked immutable cannot edit delete") {
            +"It likely falls inside an active Freeze Period or is marked frozen. Check "
            path("Settings → SMS & Email Tracking → Freeze Periods")
            +" to disable or adjust that date range temporarily."
        },
        Faq("Why are Income, Investments, or Balances showing dots (••••)?", "hidden dots mask privacy lock sensitive data") {
            +"Lock Sensitive Data or quick-hide is active. Tap the lock/eye icon on Home, Transactions, Analytics, or AI Chat to reveal (sensitive data auto-relocks 15 seconds after leaving the app). You can adjust it under "
            path("Settings → Security")
            +"."
        },
        Faq("I triggered Shake Lock by accident. Why won't shaking unlock it?", "shake lock anti-theft unlock motion") {
            +"By design, Anti-Theft & Shake Lock is strictly one-way so sudden movement can never expose your financial data. Unlock with your fingerprint, face, device lock, or custom 4–6 digit App PIN."
        },
        Faq("Can I import my old PennyWise .pennywisebackup file?", "pennywise migrate import old backup pwenc") {
            +"Yes. Go to "
            path("Settings → Data & Backup → Import Data")
            +" and pick your .pennywisebackup file (plain or PWENC encrypted, including refund_links). New exports from ${BrandConfig.APP_NAME} use the .autocent format."
        },
        Faq("A backup won't restore or fails on schedule.", "restore import backup failed error passphrase cron profile") {
            +"Update ${BrandConfig.APP_NAME} first, because newer versions read older backups. Double-check your AES-256-GCM passphrase if encrypted, and check Google Drive sign-in or folder permissions for Backup Profiles. If it still fails, open an issue on "
            a(href = BrandConfig.ISSUES_URL) { +"GitHub" }
            +" with the error if it persists."
        },
        Faq("Why are Email Sync transactions delayed or missing my bank?", "email sync hdfc imap oauth bridge ntfy idle delay") {
            +"Email Sync currently supports HDFC Bank out of the box. In Direct Polling mode, background emails wait for your polling interval unless you open the app, enable Direct IMAP IDLE, or pair the self-hosted Email Bridge with ntfy."
        },
        Faq("Why is a Tracking-Only account missing from Home balances and Analytics?", "tracking only ignored account missing balance") {
            +"Tracking-Only accounts record incoming SMS for auditing while staying excluded from Home balances, Analytics, manual entry pickers, and AI totals. Change the account status from "
            path("Manage Accounts → ⋮")
            +" to include it again."
        },
        Faq("How do refund and reimbursement links affect my totals?", "refund reimbursement link net surplus earnings") {
            +"Linked expenses display their net out-of-pocket cost across lists, Home, Analytics, AI, and the Web Dashboard (with splits scaled proportionally). If reimbursements exceed what you spent, the surplus counts as Income under Reimbursement Earnings."
        },
        Faq("How does Mark as reimbursable work?", "reimbursable reminder postpone expected settlement time") {
            +"Tap + Mark as reimbursable below the category pill (while adding an Expense or Credit manually or on its Transaction Details card) to set an expected amount (capped at the transaction total), date & time (defaults to 7 days out at the transaction's time), and optional daily reminders fired at that exact time starting 3 days before. Reminders never alter totals until a reimbursement is linked, stop automatically when settled, and include a Postpone action that jumps straight to the editor."
        },
        Faq("Financial Brain shows Critical or Wants Debt. How do I fix it?", "financial brain critical wants debt runway reset model") {
            +"Verify your Liquid Cash amount and birthdate/city tier under Financial Brain Configuration (tap Calculate from app data to refresh cash), check any large irregular purchases that belong in Sinking Funds, or switch budgeting models. See the full "
            a(href = "${BrandConfig.REPO_URL}/blob/main/docs/FINANCIAL_BRAIN_GUIDE.md") { +"Financial Brain Math Guide" }
            +"."
        },
        Faq("How do I stop seeing so many transactions in Tags Review?", "tags review needs wants notification 12am reminder") {
            +"Create Automatic Rules that tag frequent merchants with NEEDS or WANTS. Rule-tagged transactions are skipped automatically. You can also turn off 12:00 AM reminders under "
            path("Settings → Accounts & Categories → Tags Review Reminders")
            +"."
        },
        Faq("My Beancount import shows duplicates or unexpected diffs.", "beancount bean gpg import diff duplicate fava") {
            +"${BrandConfig.APP_NAME}'s Beancount importer uses 3-tier deduplication and lets you expand every New, To Update, or Unchanged entry before committing. Linked duplicates export as posting-free custom \"autocent-duplicate-transaction\" directives so Fava balances stay clean."
        },
        Faq("A balance is wrong.", "incorrect balance mismatch fix") {
            +"Balances come from the latest SMS that mentions one. "
            a(href = "/guide/accounts") { +"Correct it in Manage Accounts" }
            +"."
        },
        Faq("New transactions stop appearing in the background.", "background battery stopped not updating notification") {
            +"Some phones (Xiaomi, Oppo, Vivo, Samsung) stop background apps. Set ${BrandConfig.APP_NAME}'s battery usage to Unrestricted, or tap sync when you open the app."
        },
        Faq("The AI model won't download, or chat is slow.", "ai model download slow chat stuck qwen gemma") {
            +"Choose a smaller model in Settings → AI Features: Gemma 3 1B-IT (557 MB), Qwen3-0.6B (585 MB), or Qwen2.5-1.5B-Instruct (1,524 MB). Downloads support pause/resume without deleting partial files; use Wi-Fi and keep roughly 2× the model size free. Replies take a few seconds, longer on older phones."
        },
        Faq("Claude, ChatGPT or the dashboard says ${BrandConfig.APP_NAME} isn't connected.", "claude chatgpt dashboard not connected session mcp caution proposals") {
            +"Pairing connects the app once; it can only read or propose edits while an AI session is on. Open "
            path("Settings → Connect Claude / ChatGPT")
            +", accept the AI Caution notice, start a 5, 15, or 30 minute session (or tap the ${BrandConfig.APP_NAME} AI Quick Settings tile), and approve any waiting proposals on your phone if Review mode is enabled."
        },
        Faq("How do I exit Demo Mode?", "demo mode exit stuck sandbox mock") {
            +"Tap Exit Demo in the Demo Mode banner at the top of Home (or in the Home ⋯ menu) and authenticate if prompted. Demo Mode never alters your real database."
        },
        Faq("How do I call Tasker or MacroDroid safely?", "tasker macrodroid automation broadcast intent secret key") {
            +"Enable Allow external automation under "
            path("Settings → Data & Backup → External Automation")
            +", set a Secret Key so other apps cannot inject entries, and follow the "
            a(href = "${BrandConfig.REPO_URL}/blob/main/docs/AUTOMATION_GUIDE.md") { +"External Automation Guide" }
            +"."
        },
        Faq("Is my data private?", "privacy secure safe data server") {
            +"Yes. SMS, emails, and transactions are processed and stored only on your phone, and local AI runs there too. No account, no ads, no telemetry SDKs, no server holding your data, and the "
            a(href = BrandConfig.REPO_URL) { +"code is open source" }
            +"."
        },
    )

    private val popular = listOf("set-up", "financial-brain", "email-sync", "privacy-lock", "backup", "beancount")

    /** Paths for the sitemap. */
    val paths: List<String> = listOf("/guide") + guides.map { "/guide/${it.slug}" } + "/guide/troubleshooting"

    private fun url(g: Guide) = "/guide/${g.slug}"
    private fun groupId(group: String) = group.lowercase().replace(' ', '-')
    private fun src(file: String) = "/static/guide/$file.webp"

    // ── Pages ────────────────────────────────────────────────────────────────

    suspend fun ApplicationCall.respondGuideHub() {
        respondGuideHtml { app ->
            page(app, "${BrandConfig.APP_NAME} help - step-by-step guides with screenshots",
                "Step-by-step help for every part of ${BrandConfig.APP_NAME}: setup, budgets, rules, AI chat, backups and more.", "/guide") {
                // Split masthead hero — completely distinct editorial layout
                section(classes = "hub-masthead") {
                    div(classes = "masthead-left") {
                        span(classes = "masthead-kicker") { +"Full Manual" }
                        h1 { +"Master every screen of ${BrandConfig.APP_NAME}." }
                        p(classes = "hub-sub") { +"Interactive walkthroughs, privacy settings, Financial Brain math, and real screenshots from the app." }
                        search(large = true)
                        div(classes = "masthead-actions") {
                            a(href = "#${groupId(groups.first())}", classes = "btn-solid") { +"Browse guides" }
                            a(href = "/tools/parse", classes = "btn-line") { +"Try SMS or Email Parser" }
                            a(href = "/guide/troubleshooting", classes = "btn-line") { +"Troubleshooting" }
                        }
                    }
                    aside(classes = "masthead-right") {
                        div(classes = "quick-head") { +"Jump to a topic" }
                        nav(classes = "quick-topics") {
                            attributes["aria-label"] = "Guide categories"
                            groups.forEachIndexed { idx, group ->
                                val count = guides.count { it.group == group }
                                a(href = "#${groupId(group)}", classes = "quick-topic") {
                                    span(classes = "qt-num") { +"%02d".format(idx + 1) }
                                    span(classes = "qt-name") { +group }
                                    span(classes = "qt-count") { +"$count" }
                                }
                            }
                        }
                        div(classes = "quick-popular") {
                            span(classes = "qp-label") { +"Shortcuts" }
                            popular.mapNotNull { s -> guides.find { it.slug == s } }.forEach { g ->
                                a(href = url(g)) { +g.title }
                            }
                        }
                    }
                }

                // Two-column desktop layout: sticky rail + wide horizontal cards
                div(classes = "hub-shell") {
                    aside(classes = "hub-rail") {
                        div(classes = "rail-sticky") {
                            p(classes = "rail-title") { +"Sections" }
                            nav {
                                groups.forEach { group ->
                                    val count = guides.count { it.group == group }
                                    a(href = "#${groupId(group)}") {
                                        span { +group }
                                        span(classes = "rail-badge") { +"$count" }
                                    }
                                }
                            }
                            div(classes = "rail-divider") {}
                            nav {
                                a(href = "/guide/troubleshooting") { span { +"Troubleshooting" } }
                                a(href = "/tools/parse") { span { +"SMS/Email Parser" } }
                                a(href = "/banks") { span { +"Supported banks" } }
                            }
                        }
                    }

                    div(classes = "hub-content") {
                        groups.forEachIndexed { idx, group ->
                            val groupGuides = guides.filter { it.group == group }
                            section(classes = "hub-group") {
                                id = groupId(group)
                                div(classes = "group-head") {
                                    span(classes = "group-num") { +"%02d".format(idx + 1) }
                                    h2 { +group }
                                    span(classes = "group-count") { +if (groupGuides.size == 1) "1 guide" else "${groupGuides.size} guides" }
                                }
                                div(classes = "cards") {
                                    groupGuides.forEach { card(it) }
                                }
                            }
                        }

                        section(classes = "support-strip") {
                            div(classes = "support-top") {
                                div {
                                    h2 { +"Common questions & fixes" }
                                    p { +"Quick answers for the things people run into most." }
                                }
                                a(href = "/guide/troubleshooting", classes = "btn-line") { +"View all answers →" }
                            }
                            div(classes = "support-grid") {
                                faqs.take(4).forEachIndexed { i, f ->
                                    a(href = "/guide/troubleshooting#q-${i + 1}", classes = "support-q") {
                                        span { +f.q }
                                        b { +"→" }
                                    }
                                }
                            }
                            div(classes = "support-banner") {
                                div {
                                    p { b { +"Found a bug?" } }
                                    p(classes = "support-note") {
                                        +"${BrandConfig.APP_NAME} is a solo fork built with a lot of AI help, so it may not always stay up to date with upstream right away. Bug fixes can take time, and I hope you do not run into any major ones. Open an issue on GitHub if something breaks."
                                    }
                                }
                                a(href = BrandConfig.ISSUES_URL, classes = "btn-solid") { +"Report an issue" }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Returns false when the slug doesn't exist, so the route can 404. */
    suspend fun ApplicationCall.respondGuidePage(slug: String): Boolean {
        if (slug == "troubleshooting") { respondTroubleshooting(); return true }
        val i = guides.indexOfFirst { it.slug == slug }
        if (i < 0) return false
        val g = guides[i]
        respondGuideHtml { app ->
            page(app, "${g.title}: ${BrandConfig.APP_NAME} guide", g.intro, url(g)) {
                articleHead(g.group, g.title, g.intro)
                val nextGuide = guides.getOrNull(i + 1)
                player(g, nextGuide?.let { url(it) }, nextGuide == null)
                section(classes = "know") {
                    h2 { +"Good to know" }
                    div(classes = "know-body") { g.details(this, app) }
                }
                prevNext(guides.getOrNull(i - 1), guides.getOrNull(i + 1))
            }
        }
        return true
    }

    private suspend fun ApplicationCall.respondTroubleshooting() {
        respondGuideHtml { app ->
            page(app, "Troubleshooting: ${BrandConfig.APP_NAME} guide", "Fixes for the ${BrandConfig.APP_NAME} questions people ask most.", "/guide/troubleshooting") {
                articleHead(null, "Troubleshooting", "Fixes for the questions people ask most.")
                div(classes = "faq faq-page") {
                    faqs.forEachIndexed { i, f ->
                        details {
                            id = "q-${i + 1}"
                            summary { +f.q }
                            p { f.a(this) }
                        }
                    }
                }
                div(classes = "stuck stuck-inline") {
                    div(classes = "stuck-ask") {
                        p { b { +"Not here?" }; +" Report a bug or ask a question on GitHub." }
                        a(href = BrandConfig.ISSUES_URL, classes = "btn-solid") { +"Report a bug" }
                    }
                }
            }
        }
    }

    // ── Building blocks ──────────────────────────────────────────────────────

    // Rendered to a string so app mode can rewrite links in one place, whatever page built them.
    private suspend fun ApplicationCall.respondGuideHtml(block: HTML.(app: Boolean) -> Unit) {
        val app = request.queryParameters["app"] == "1"
        val html = "<!DOCTYPE html>\n" + createHTML().html { block(app) }
        respondText(if (app) appModeLinks(html) else html, ContentType.Text.Html)
    }

    private val siteLink = Regex("""<a\b[^>]*\bhref="/(?!guide)[^"]*"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
    private val guideLink = Regex("""href="(/guide[^"#?]*)(#[^"]*)?"""")

    /** Links to other site pages become plain text; guide links keep app mode. */
    internal fun appModeLinks(html: String): String =
        html.replace(siteLink, "$1").replace(guideLink) { m -> "href=\"${m.groupValues[1]}?app=1${m.groupValues[2]}\"" }

    private fun HTML.page(app: Boolean, title: String, description: String, path: String, content: DIV.() -> Unit) {
        lang = "en"
        head {
            commonHead(title, description, path)
            style { unsafe { +commonStyles; +guideStyles } }
        }
        body {
            if (app) appHeader() else siteHeader(currentPage = "guide")
            div(classes = "guide") { content() }
            if (!app) {
                div(classes = "guide-tip") {
                    p(classes = "muted") {
                        +"${BrandConfig.APP_NAME} is completely free, open source, and has no Pro tier or paid features. If it saves you time and you want to help cover AI tokens or hosting, a small tip is very appreciated! Donation details are in the app settings."
                    }
                }
                siteFooter()
            }
            script(type = "application/json") { id = "guide-index"; unsafe { +(if (app) appSearchIndex else searchIndex) } }
            script { unsafe { +guideScript.replace("__ISSUES_URL__", BrandConfig.ISSUES_URL) } }
        }
    }

    private fun FlowContent.appHeader() {
        div(classes = "header") {
            div(classes = "header-content") {
                div(classes = "logo-section") {
                    img(src = "/static/logo.png", alt = "", classes = "logo")
                    span(classes = "logo-text") { +"${BrandConfig.APP_NAME} guide" }
                }
                nav(classes = "nav-links") { a(href = "/guide") { +"All guides" } }
            }
        }
    }

    private fun DIV.articleHead(group: String?, title: String, intro: String) {
        div(classes = "art-top") {
            nav(classes = "crumbs") {
                attributes["aria-label"] = "Breadcrumb"
                a(href = "/guide") { +"Guide" }
                if (group != null) { span { +"/" }; a(href = "/guide#${groupId(group)}") { +group } }
            }
            search(large = false)
        }
        header(classes = "art-head") {
            h1 { +title }
            p { +intro }
        }
    }

    private fun FlowContent.search(large: Boolean) {
        div(classes = if (large) "g-search large" else "g-search") {
            label(classes = "sr-only") { htmlFor = if (large) "guide-q" else "guide-q-small"; +"Search the guide" }
            input(type = InputType.search) {
                id = if (large) "guide-q" else "guide-q-small"
                placeholder = if (large) "Search, e.g. backup, budget, duplicate" else "Search the guide"
                attributes["autocomplete"] = "off"
                attributes["spellcheck"] = "false"
                attributes["role"] = "combobox"
                attributes["aria-expanded"] = "false"
                attributes["aria-autocomplete"] = "list"
                attributes["data-search"] = ""
            }
            kbd { +"/" }
            ul(classes = "g-hits") { attributes["role"] = "listbox"; attributes["hidden"] = "" }
        }
    }

    private fun FlowContent.card(g: Guide) {
        a(href = url(g), classes = "card") {
            div(classes = "peek") {
                img(src = src(g.cover ?: g.steps.first().shot), alt = "") {
                    width = "540"; height = "1118"
                    attributes["loading"] = "lazy"
                    attributes["decoding"] = "async"
                }
            }
            div(classes = "card-body") {
                h3 { +g.title }
                p { +g.intro }
                span(classes = "card-meta") { +if (g.steps.size == 1) "1 screen" else "${g.steps.size} steps" }
            }
        }
    }

    // All steps are rendered server-side; the script shows one at a time. Without JS
    // they read as a numbered list of screens.
    private fun FlowContent.player(g: Guide, nextGuideUrl: String?, isLastGuide: Boolean) {
        section(classes = "player") {
            attributes["aria-label"] = "${g.title}, step by step"
            if (nextGuideUrl != null) {
                attributes["data-next-guide"] = nextGuideUrl
            } else if (isLastGuide) {
                attributes["data-start-over"] = "${url(guides.first())}#step-1"
            }
            ol(classes = "steps-list") {
                g.steps.forEachIndexed { n, st ->
                    li(classes = "step") {
                        id = "step-${n + 1}"
                        div(classes = "phone") {
                            div(classes = "screen") {
                                img(src = src(st.shot), alt = st.title) {
                                    width = "540"; height = "1118"
                                    attributes["loading"] = if (n == 0) "eager" else "lazy"
                                }
                                if (st.x != null && st.y != null) {
                                    span(classes = "tap") {
                                        attributes["style"] = "left:${st.x}%;top:${st.y}%"
                                        attributes["aria-hidden"] = "true"
                                    }
                                }
                            }
                        }
                        div(classes = "step-copy") {
                            if (g.steps.size > 1) p(classes = "step-count") { +"Step ${n + 1} of ${g.steps.size}" }
                            h2 { +st.title }
                            p { +st.text }
                        }
                    }
                }
            }
            if (g.steps.size > 1) {
                div(classes = "player-nav") {
                    div(classes = "dots") { g.steps.forEach { _ -> span() } }
                    button(classes = "back") { type = ButtonType.button; +"Back" }
                    button(classes = "next") { type = ButtonType.button; +"Next" }
                }
            }
        }
    }

    private fun DIV.prevNext(prev: Guide?, next: Guide?) {
        nav(classes = "pager") {
            attributes["aria-label"] = "More guides"
            if (prev != null) a(href = url(prev), classes = "pg prev") { span { +"Previous" }; b { +prev.title } } else div {}
            if (next != null) a(href = url(next), classes = "pg next") { span { +"Next" }; b { +next.title } }
            else a(href = "/guide/troubleshooting", classes = "pg next") { span { +"Still stuck?" }; b { +"Troubleshooting" } }
        }
    }

    private fun DL.def(term: String, desc: String) { dt { +term }; dd { +desc } }

    private fun FlowContent.type(name: String, desc: String) { div(classes = "type") { b { +name }; span { +desc } } }

    private fun FlowContent.path(text: String) { span(classes = "path") { +text } }

    // ── Search index (embedded as JSON on every page) ────────────────────────

    private fun plain(block: DIV.() -> Unit): String =
        createHTML().div { block() }.replace(Regex("<[^>]+>"), " ").replace("&amp;", "&").replace(Regex("\\s+"), " ").trim()

    // Built per mode so app-mode search can't surface text the app-mode page leaves out.
    private val searchIndex: String by lazy { buildIndex(app = false) }
    private val appSearchIndex: String by lazy { buildIndex(app = true) }

    private fun buildIndex(app: Boolean): String =
        buildJsonArray {
            guides.forEach { g ->
                addJsonObject {
                    put("kind", "Guide"); put("title", g.title); put("where", g.group); put("url", url(g))
                    put("text", g.intro + " " + plain { g.details(this, app) }); put("k", g.keywords)
                }
                g.steps.forEachIndexed { n, st ->
                    addJsonObject {
                        put("kind", "Step"); put("title", st.title); put("where", g.title)
                        put("url", url(g) + "#step-${n + 1}"); put("text", st.text); put("k", "")
                    }
                }
            }
            faqs.forEachIndexed { i, f ->
                addJsonObject {
                    put("kind", "Answer"); put("title", f.q); put("where", "Troubleshooting")
                    put("url", "/guide/troubleshooting#q-${i + 1}"); put("text", plain { p { f.a(this) } }); put("k", f.k)
                }
            }
        }.toString().replace("</", "<\\/")

    private val guideScript = """
        // Step player: one step at a time, deep-linkable as #step-N.
        // Last step jumps to the next guide (or starts over at Set up Autocent on the final guide).
        document.querySelectorAll('.player').forEach(function (pl) {
          var steps = pl.querySelectorAll('.step'), dots = pl.querySelectorAll('.dots span');
          var back = pl.querySelector('.back'), next = pl.querySelector('.next'), i = 0;
          var APP = /[?&]app=1(&|$)/.test(location.search);
          var nextGuide = pl.getAttribute('data-next-guide');
          var startOver = pl.getAttribute('data-start-over');
          function withApp(u) {
            if (!APP) return u;
            var h = u.indexOf('#'), base = h < 0 ? u : u.slice(0, h);
            return base + '?app=1' + (h < 0 ? '' : u.slice(h));
          }
          if (!next) return;
          pl.classList.add('js');
          function show(n, fromHash) {
            i = Math.max(0, Math.min(steps.length - 1, n));
            steps.forEach(function (s, k) { s.hidden = k !== i; });
            dots.forEach(function (d, k) { d.className = k === i ? 'on' : (k < i ? 'done' : ''); });
            back.disabled = i === 0;
            if (i === steps.length - 1) {
              next.textContent = nextGuide ? 'Jump to next Guide' : 'Start over';
            } else {
              next.textContent = 'Next';
            }
            if (!fromHash) history.replaceState(null, '', i ? '#step-' + (i + 1) : location.pathname + location.search);
          }
          back.addEventListener('click', function () { show(i - 1); });
          next.addEventListener('click', function () {
            if (i === steps.length - 1) {
              if (nextGuide) { location.href = withApp(nextGuide); return; }
              if (startOver) { location.href = withApp(startOver); return; }
              show(0);
              return;
            }
            show(i + 1);
          });
          document.addEventListener('keydown', function (e) {
            if (document.activeElement && document.activeElement.tagName === 'INPUT') return;
            if (e.key === 'ArrowRight') show(i + 1);
            if (e.key === 'ArrowLeft') show(i - 1);
          });
          function fromHash() {
            var m = /^#step-(\d+)$/.exec(location.hash);
            show(m ? +m[1] - 1 : 0, true);
            if (m) pl.scrollIntoView({ block: 'start' });
          }
          window.addEventListener('hashchange', fromHash);
          fromHash();
        });

        // Troubleshooting deep links open their answer.
        function openFaq() {
          var d = /^#q-\d+$/.test(location.hash) && document.querySelector('details' + location.hash);
          if (d) { d.open = true; d.classList.remove('flash'); void d.offsetWidth; d.classList.add('flash'); }
        }
        window.addEventListener('hashchange', openFaq); openFaq();

        // Save as PDF: print every answer, then put them back as they were.
        var closedForPrint = [];
        window.addEventListener('beforeprint', function () {
          closedForPrint = [].filter.call(document.querySelectorAll('details'), function (d) { return !d.open; });
          closedForPrint.forEach(function (d) { d.open = true; });
        });
        window.addEventListener('afterprint', function () { closedForPrint.forEach(function (d) { d.open = false; }); });

        // Search: a dropdown over an index of every guide, step and answer.
        (function () {
          var APP = /[?&]app=1(&|$)/.test(location.search);
          function withApp(u) {
            if (!APP) return u;
            var h = u.indexOf('#'), base = h < 0 ? u : u.slice(0, h);
            return base + '?app=1' + (h < 0 ? '' : u.slice(h));
          }
          var idx = JSON.parse(document.getElementById('guide-index').textContent);
          var STOP = { a: 1, an: 1, the: 1, to: 1, my: 1, is: 1, i: 1, how: 1, do: 1, of: 1, in: 1, on: 1, for: 1, it: 1, can: 1, what: 1, why: 1, with: 1, and: 1, or: 1, me: 1, are: 1, be: 1 };
          function terms(v) {
            return v.toLowerCase().split(/[^a-z0-9]+/).filter(function (w) { return w.length > 1 && !STOP[w]; })
              .map(function (w) { return w.length > 4 ? w.replace(/(ing|ed|es|s)$/, '') : w; });
          }
          function esc(s) { return s.replace(/[&<>"]/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]; }); }
          // One regex over raw text, so a short word can't match inside an inserted <mark>.
          function mark(s, words) {
            if (!words.length) return esc(s);
            var re = new RegExp('(' + words.map(function (w) { return w.replace(/[.*+?^{}()|[\]\\$]/g, '\\$&'); }).join('|') + ')', 'ig');
            return s.split(re).map(function (part, k) { return k % 2 ? '<mark>' + esc(part) + '</mark>' : esc(part); }).join('');
          }
          function snippet(s, words) {
            var low = s.toLowerCase(), at = -1;
            words.forEach(function (w) { var p = low.indexOf(w); if (p >= 0 && (at < 0 || p < at)) at = p; });
            if (at < 0 || s.length <= 110) return s.slice(0, 110) + (s.length > 110 ? '…' : '');
            var from = Math.max(0, s.lastIndexOf(' ', Math.max(0, at - 30)) + 1);
            return (from ? '…' : '') + s.slice(from, from + 110) + (from + 110 < s.length ? '…' : '');
          }
          function search(v) {
            var words = terms(v), seen = {}, need = Math.max(1, Math.ceil(words.length * 0.6));
            if (!words.length) return [];
            return idx.map(function (e, i) {
              var title = e.title.toLowerCase(), body = (e.text + ' ' + e.k).toLowerCase(), m = 0, score = 0;
              words.forEach(function (w) {
                var t = title.indexOf(w);
                if (t >= 0) { m++; score += t === 0 ? 4 : 3; }
                else if (body.indexOf(w) >= 0) { m++; score += 1; }
                if (e.k.indexOf(w) >= 0) score += 2;
              });
              if (m < need) return null;
              if (e.kind === 'Guide') score += 1;
              return { e: e, m: m, score: score, i: i };
            }).filter(Boolean).sort(function (a, b) { return b.m - a.m || b.score - a.score || a.i - b.i; }).filter(function (h) {
              // Dedupe after sorting so the best entry for a title survives.
              var key = h.e.title + '|' + h.e.where; if (seen[key]) return false; seen[key] = 1; return true;
            }).slice(0, 8);
          }
          document.querySelectorAll('[data-search]').forEach(function (q) {
            var box = q.parentNode.querySelector('.g-hits'), hits = [], active = 0;
            box.id = q.id + '-hits'; q.setAttribute('aria-controls', box.id);
            function close() { box.hidden = true; q.setAttribute('aria-expanded', 'false'); q.removeAttribute('aria-activedescendant'); }
            function render() {
              var v = q.value, words = terms(v);
              hits = []; active = 0;
              if (!v.trim()) { close(); return; }
              hits = search(v);
              box.innerHTML = hits.length ? hits.map(function (h, n) {
                var e = h.e;
                return '<li role="option" id="' + box.id + '-' + n + '"' + (n === 0 ? ' aria-selected="true"' : '') + '>' +
                  '<a class="g-hit" href="' + withApp(e.url) + '" tabindex="-1">' +
                  '<span class="hit-kind hit-' + e.kind.toLowerCase() + '">' + e.kind + '</span>' +
                  '<span class="hit-body"><span class="hit-title">' + mark(e.title, words) + '</span>' +
                  '<span class="hit-where">' + esc(e.where) + '</span>' +
                  (e.text ? '<span class="hit-text">' + mark(snippet(e.text, words), words) + '</span>' : '') + '</span></a></li>';
              }).join('') : '<li class="g-nohit">Nothing matches “' + esc(v.trim()) + '”. Try another word, or <a href="__ISSUES_URL__">open an issue on GitHub</a>.</li>';
              box.hidden = false; q.setAttribute('aria-expanded', 'true');
              if (hits.length) q.setAttribute('aria-activedescendant', box.id + '-0');
            }
            function move(d) {
              if (!hits.length) return;
              active = (active + d + hits.length) % hits.length;
              box.querySelectorAll('li[role=option]').forEach(function (li, n) {
                if (n === active) { li.setAttribute('aria-selected', 'true'); li.scrollIntoView({ block: 'nearest' }); } else li.removeAttribute('aria-selected');
              });
              q.setAttribute('aria-activedescendant', box.id + '-' + active);
            }
            q.addEventListener('input', render);
            q.addEventListener('focus', function () { if (q.value.trim()) render(); });
            q.addEventListener('keydown', function (ev) {
              if (ev.key === 'ArrowDown') { ev.preventDefault(); move(1); }
              else if (ev.key === 'ArrowUp') { ev.preventDefault(); move(-1); }
              else if (ev.key === 'Enter' && !box.hidden && hits[active]) { ev.preventDefault(); close(); location.href = withApp(hits[active].e.url); }
              else if (ev.key === 'Escape') { if (box.hidden) q.value = ''; close(); }
            });
            box.addEventListener('mousemove', function (ev) {
              var li = ev.target.closest('li[role=option]'); if (!li) return;
              var n = [].indexOf.call(box.children, li); if (n !== active) move(n - active);
            });
            box.addEventListener('click', close);
            document.addEventListener('click', function (ev) { if (!q.parentNode.contains(ev.target)) close(); });
          });
          document.addEventListener('keydown', function (ev) {
            var tag = document.activeElement.tagName;
            if (ev.key === '/' && tag !== 'INPUT' && tag !== 'TEXTAREA') {
              var q = document.querySelector('[data-search]'); if (q) { ev.preventDefault(); q.focus(); q.select(); }
            }
          });
        })();
    """

    // Radius scale: 12px controls and small panels, 18px cards and the player, 30px phone frames.
    private val guideStyles = """
        .guide { max-width: 1280px; margin: 0 auto; padding: 12px 24px 24px; }
        .guide-tip { max-width: 1280px; margin: 0 auto; padding: 0 24px; }
        .guide-tip p { text-align: center; margin: 0 auto; max-width: 68ch; }
        .sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0 0 0 0); white-space: nowrap; }

        /* ── Masthead Hero (Split Editorial Layout) ── */
        .hub-masthead {
          display: grid; grid-template-columns: minmax(0, 1.35fr) minmax(300px, 0.9fr); gap: 28px;
          padding: 38px 40px; margin: 8px 0 42px;
          background:
            radial-gradient(600px 360px at 0% 0%, rgba(16, 185, 129, 0.22), transparent 65%),
            radial-gradient(480px 320px at 100% 100%, rgba(45, 212, 191, 0.14), transparent 65%),
            var(--surface);
          border: 1px solid var(--line);
          border-radius: 28px;
          box-shadow: 0 28px 64px -32px rgba(0, 0, 0, 0.85), inset 0 1px 0 rgba(255, 255, 255, 0.08);
        }
        .masthead-left { display: flex; flex-direction: column; justify-content: center; }
        .masthead-kicker {
          align-self: flex-start; font-family: var(--mono); font-size: 12.5px; font-weight: 500;
          letter-spacing: .09em; text-transform: uppercase; color: var(--blue);
          background: rgba(52, 211, 153, 0.12); border: 1px solid var(--line);
          padding: 5px 13px; border-radius: 999px; margin-bottom: 18px;
        }
        .hub-masthead h1 {
          font-size: clamp(40px, 5vw, 62px); line-height: 1.02; letter-spacing: -.04em;
          font-weight: 800; margin: 0 0 16px;
          background: linear-gradient(135deg, #ECFDF5 32%, #6EE7B7 78%, #2DD4BF 100%);
          -webkit-background-clip: text; -webkit-text-fill-color: transparent; background-clip: text;
        }
        .hub-sub { font-size: 19.5px; line-height: 1.55; color: #BFD2CB; margin: 0 0 28px; max-width: 44ch; }
        .masthead-actions { display: flex; flex-wrap: wrap; gap: 10px; margin-top: 18px; }

        .masthead-right {
          background: rgba(6, 12, 10, 0.62); border: 1px solid var(--line-soft);
          border-radius: 20px; padding: 22px; display: flex; flex-direction: column; gap: 14px;
        }
        .quick-head { font-family: var(--mono); font-size: 12px; letter-spacing: .1em; text-transform: uppercase; color: var(--muted); }
        .quick-topics { display: flex; flex-direction: column; gap: 4px; }
        .quick-topic {
          display: flex; align-items: center; gap: 12px; padding: 9px 12px; border-radius: 12px;
          text-decoration: none; color: var(--text); font-size: 15.5px; font-weight: 600;
          transition: background .15s, color .15s, transform .15s;
        }
        .quick-topic:hover { background: rgba(52, 211, 153, 0.12); color: #A7F3D0; transform: translateX(3px); }
        .qt-num { font-family: var(--mono); font-size: 12px; color: var(--blue); width: 22px; }
        .qt-name { flex: 1; }
        .qt-count { font-family: var(--mono); font-size: 12px; color: var(--muted); padding: 2px 8px; border-radius: 999px; background: rgba(255,255,255,0.05); }
        .quick-popular { display: flex; flex-wrap: wrap; align-items: center; gap: 7px; padding-top: 12px; border-top: 1px solid var(--line-soft); }
        .qp-label { font-family: var(--mono); font-size: 11.5px; color: var(--muted); text-transform: uppercase; letter-spacing: .08em; margin-right: 4px; }
        .quick-popular a {
          color: #D1FAE5; text-decoration: none; font-size: 13.5px; font-weight: 500;
          padding: 4px 11px; border-radius: 999px; background: rgba(52,211,153,.09); border: 1px solid var(--line);
          transition: background .15s, border-color .15s;
        }
        .quick-popular a:hover { background: rgba(52,211,153,.18); border-color: var(--blue); }

        /* ── Two-Column Docs Shell ── */
        .hub-shell { display: grid; grid-template-columns: 236px minmax(0, 1fr); gap: 36px; align-items: start; }
        .hub-rail { position: sticky; top: 96px; }
        .rail-sticky {
          background: var(--surface); border: 1px solid var(--line-soft); border-radius: 20px; padding: 18px 14px;
        }
        .rail-title { font-family: var(--mono); font-size: 11.5px; letter-spacing: .1em; text-transform: uppercase; color: var(--muted); margin: 0 0 10px 10px; }
        .rail-sticky nav { display: flex; flex-direction: column; gap: 3px; }
        .rail-sticky nav a {
          display: flex; align-items: center; justify-content: space-between; gap: 8px;
          padding: 9px 11px; border-radius: 11px; text-decoration: none;
          color: #CBDCD6; font-size: 15px; font-weight: 550; transition: background .15s, color .15s;
        }
        .rail-sticky nav a:hover { background: rgba(52, 211, 153, 0.11); color: var(--text); }
        .rail-badge { font-family: var(--mono); font-size: 11.5px; color: var(--blue); background: rgba(52,211,153,.1); padding: 2px 7px; border-radius: 999px; }
        .rail-divider { height: 1px; background: var(--line-soft); margin: 12px 6px; }

        /* ── Category Sections & Horizontal Feature Cards ── */
        .hub-content { min-width: 0; }
        .hub-group { padding-top: 12px; margin-bottom: 58px; scroll-margin-top: 98px; }
        .group-head {
          display: flex; align-items: baseline; gap: 12px;
          margin: 0 0 20px; padding-bottom: 12px; border-bottom: 1px solid var(--line-soft);
        }
        .group-num { font-family: var(--mono); font-size: 14px; font-weight: 600; color: var(--blue); }
        .group-head h2 { font-size: 28px; font-weight: 800; letter-spacing: -.03em; margin: 0; }
        .group-count { margin-left: auto; font-family: var(--mono); font-size: 13px; color: var(--muted); }

        .cards { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
        .card {
          display: flex; flex-direction: row; align-items: stretch;
          background: var(--surface); border: 1px solid var(--line-soft); border-radius: 20px;
          overflow: hidden; text-decoration: none; color: inherit; margin-top: 0; padding: 0;
          box-shadow: inset 0 1px 0 rgba(255,255,255,.04);
          transition: border-color .2s, transform .2s cubic-bezier(.16,1,.3,1), box-shadow .2s, background .2s;
        }
        .card:hover {
          border-color: var(--blue); background: var(--surface-2);
          transform: translateY(-3px);
          box-shadow: 0 20px 44px -26px rgba(16,185,129,.45), inset 0 1px 0 rgba(255,255,255,.08);
        }
        .card:active { transform: translateY(-1px) scale(.995); }
        .peek {
          flex: 0 0 118px; padding: 14px 0 0 14px; overflow: hidden;
          background: radial-gradient(circle at 30% 10%, rgba(52,211,153,.16), transparent 72%);
          display: flex; align-items: flex-start;
        }
        .peek img {
          display: block; width: 100%; height: 158px; object-fit: cover; object-position: top center;
          border-radius: 14px 14px 0 0; border: 1px solid rgba(255,255,255,.14); border-bottom: 0;
          box-shadow: 0 12px 24px -10px rgba(0,0,0,.7);
          transition: transform .3s cubic-bezier(.16,1,.3,1);
        }
        .card:hover .peek img { transform: translateY(-5px) scale(1.02); }
        .card-body { padding: 18px 20px; display: flex; flex-direction: column; flex: 1; min-width: 0; }
        .card-body h3 { font-size: 19px; font-weight: 800; letter-spacing: -.02em; margin: 0 0 8px; line-height: 1.25; }
        .card-body p { font-size: 15.5px; color: #B5C9C2; line-height: 1.55; margin: 0 0 14px; flex: 1; }
        .card-meta {
          align-self: flex-start; font-family: var(--mono); font-size: 12.5px; font-weight: 500;
          color: var(--blue); background: rgba(52,211,153,.1); border: 1px solid var(--line);
          padding: 4px 11px; border-radius: 999px;
        }

        /* ── Bottom Support Strip ── */
        .support-strip {
          margin-top: 24px; padding: 32px; border-radius: 24px;
          background: var(--surface); border: 1px solid var(--line-soft);
          display: flex; flex-direction: column; gap: 22px;
        }
        .support-top { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 14px; }
        .support-top h2 { font-size: 26px; font-weight: 800; margin: 0 0 4px; }
        .support-top p { color: var(--muted); font-size: 16.5px; margin: 0; }
        .support-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
        .support-q {
          display: flex; align-items: center; justify-content: space-between; gap: 14px;
          padding: 16px 18px; border-radius: 14px;
          background: rgba(255,255,255,0.03); border: 1px solid var(--line-soft);
          text-decoration: none; color: var(--text); font-size: 16px; font-weight: 600;
          transition: border-color .15s, background .15s, transform .15s;
        }
        .support-q:hover { border-color: var(--blue); background: rgba(52,211,153,.08); transform: translateY(-1px); }
        .support-q b { color: var(--blue); font-family: var(--mono); flex: none; }
        .support-banner {
          display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 14px;
          padding: 20px 24px; border-radius: 16px;
          background: linear-gradient(90deg, rgba(16,185,129,.14), rgba(45,212,191,.07));
          border: 1px solid var(--line);
        }
        .support-banner p { margin: 0; font-size: 16.5px; color: #D1E7DF; }
        .support-banner p.support-note { margin-top: 6px; font-size: 15px; color: #B4C8C1; max-width: 62ch; line-height: 1.55; }
        .support-banner b { color: var(--text); }

        .btn-solid, .btn-line { display: inline-block; padding: 12px 22px; border-radius: 999px; font-weight: 700; font-size: 15.5px; text-decoration: none; transition: transform .15s, background .15s, border-color .15s, box-shadow .15s; }
        .btn-solid { background: var(--blue); color: #052E16; }
        .btn-solid:hover { background: #6EE7B7; transform: translateY(-1px); box-shadow: 0 10px 26px -10px rgba(52,211,153,.55); }
        .btn-line { color: var(--text); border: 1px solid var(--line); background: rgba(255,255,255,0.02); }
        .btn-line:hover { border-color: var(--blue); background: rgba(52,211,153,.09); }
        .stuck { display: grid; grid-template-columns: 1fr; gap: 18px; margin-top: 48px; }
        .stuck-inline .stuck-ask { flex-direction: row; align-items: center; flex-wrap: wrap; background: var(--surface); border: 1px solid var(--line); border-radius: 20px; padding: 22px 26px; }
        .stuck-inline .stuck-ask p { margin: 0 auto 0 0; font-size: 16.5px; color: #C2D4CE; }

        /* Search */
        .g-search { position: relative; z-index: 40; }
        .g-search input { width: 100%; height: 50px; padding: 0 46px 0 18px; color: var(--text); font-family: var(--body); font-size: 16px; border-radius: 14px; background: rgba(12, 22, 19, 0.94); border: 1px solid var(--line-soft); -webkit-appearance: none; transition: border-color .18s, box-shadow .18s, background .18s; }
        .g-search.large input { height: 64px; padding: 0 60px 0 24px; font-size: 18px; border-radius: 18px; box-shadow: 0 18px 40px -24px rgba(0,0,0,.85), inset 0 1px 0 rgba(255,255,255,.06); }
        .g-search input::-webkit-search-cancel-button { -webkit-appearance: none; }
        .g-search input::placeholder { color: var(--muted); }
        .g-search input:hover { border-color: var(--line); }
        .g-search input:focus { outline: none; border-color: var(--blue); background: var(--surface-2); box-shadow: 0 0 0 4px var(--accent-glow); }
        .g-search kbd { position: absolute; right: 14px; top: 25px; transform: translateY(-50%); font-family: var(--mono); font-size: 13px; color: var(--muted); border: 1px solid var(--line); border-radius: 7px; padding: 2px 8px; pointer-events: none; }
        .g-search.large kbd { top: 32px; right: 18px; }
        .g-search input:focus + kbd, .g-search input:not(:placeholder-shown) + kbd { display: none; }
        .g-hits { position: absolute; top: calc(100% + 8px); left: 0; right: 0; min-width: 300px; margin: 0; padding: 8px; list-style: none; background: var(--surface-2); border: 1px solid var(--line); border-radius: 16px; box-shadow: 0 24px 60px -16px rgba(0,0,0,.8); max-height: min(480px, 65vh); overflow-y: auto; }
        .g-search:not(.large) .g-hits { left: auto; width: min(520px, 92vw); }
        .g-hit { display: flex; gap: 14px; align-items: flex-start; padding: 12px 14px; border-radius: 12px; text-decoration: none; color: inherit; }
        li[aria-selected="true"] > .g-hit { background: rgba(52,211,153,.14); }
        .hit-kind { flex: 0 0 68px; margin-top: 2px; font-size: 12px; font-weight: 700; color: var(--muted); }
        .hit-guide { color: var(--blue); }
        .hit-body { display: flex; flex-direction: column; gap: 3px; min-width: 0; }
        .hit-title { color: var(--text); font-weight: 700; font-size: 16px; }
        .hit-where { color: var(--muted); font-size: 13px; }
        .hit-text { color: #B4C8C1; font-size: 14.5px; line-height: 1.5; margin-top: 2px; }
        .g-hits mark { background: none; color: var(--blue); font-weight: 700; }
        .g-nohit { padding: 16px 14px; color: var(--muted); font-size: 15.5px; }
        .g-nohit a { color: var(--blue); }

        /* Guide article page */
        .art-top { display: flex; align-items: center; justify-content: space-between; gap: 24px; padding: 20px 0 0; }
        .art-top .g-search { width: 320px; }
        .crumbs { font-size: 15.5px; display: flex; gap: 10px; }
        .crumbs a { color: var(--muted); text-decoration: none; }
        .crumbs a:hover { color: var(--text); }
        .crumbs span { color: var(--line); }
        .art-head { padding: 30px 0 30px; max-width: 780px; }
        .art-head h1 { font-size: clamp(34px, 4.6vw, 52px); line-height: 1.05; letter-spacing: -.035em; font-weight: 800; margin: 0 0 14px; }
        .art-head p { font-size: 20px; color: var(--muted); margin: 0; line-height: 1.55; }

        .player { position: relative; background: var(--surface); border: 1px solid var(--line); border-radius: 28px; padding: 40px 46px; box-shadow: 0 28px 68px -32px rgba(0,0,0,.8), inset 0 1px 0 rgba(255,255,255,.06); }
        .steps-list { list-style: none; margin: 0; padding: 0; }
        .player:not(.js) .step + .step { margin-top: 44px; }
        .step { display: grid; grid-template-columns: 286px minmax(0, 1fr); gap: 64px; align-items: center; scroll-margin-top: 84px; }
        .step[hidden] { display: none; }
        .player.js .step:not([hidden]) .step-copy { animation: in .35s cubic-bezier(.16,1,.3,1); }
        @keyframes in { from { opacity: 0; transform: translateY(8px); } }
        .player.js .step-copy { padding-bottom: 78px; }
        .step-count { font-family: var(--mono); font-size: 13.5px; color: var(--blue); margin: 0 0 12px; }
        .step-copy h2 { font-size: clamp(26px, 3.2vw, 36px); font-weight: 800; letter-spacing: -.03em; line-height: 1.1; margin: 0 0 16px; }
        .step-copy p:last-child { font-size: 19px; line-height: 1.62; color: #C2D4CE; max-width: 42ch; margin: 0; }
        .phone { border-radius: 34px; padding: 9px; background: #040908; border: 1px solid var(--line); box-shadow: 0 30px 68px -24px rgba(0,0,0,.85), 0 0 0 1px rgba(52,211,153,.1), inset 0 1px 0 rgba(255,255,255,.06); }
        .screen { position: relative; }
        .screen img { display: block; width: 100%; height: auto; border-radius: 26px; background: var(--surface); }
        .tap { position: absolute; width: 46px; height: 46px; margin: -23px 0 0 -23px; border-radius: 50%; border: 3px solid var(--blue); box-shadow: 0 0 0 4px rgba(52,211,153,.28); pointer-events: none; }
        .tap::after { content: ""; position: absolute; inset: -3px; border-radius: 50%; border: 2px solid var(--blue); animation: tap 1.6s ease-out infinite; }
        @keyframes tap { from { transform: scale(1); opacity: .9; } to { transform: scale(1.9); opacity: 0; } }
        .player-nav { display: none; position: absolute; left: calc(46px + 286px + 64px); right: 46px; bottom: 36px; align-items: center; gap: 12px; }
        .player.js .player-nav { display: flex; }
        .dots { display: flex; gap: 7px; margin-right: auto; }
        .dots span { width: 9px; height: 9px; border-radius: 50%; background: var(--line); transition: background .2s, width .2s; }
        .dots span.done { background: var(--muted); }
        .dots span.on { background: var(--blue); width: 26px; border-radius: 5px; }
        .player-nav button { min-width: 112px; padding: 12px 22px; font-size: 15.5px; border-radius: 13px; }
        .back { background: transparent; color: var(--text); border-color: var(--line); }
        .back:hover { border-color: var(--muted); }
        .player-nav .next:hover { background: var(--blue); border-color: var(--blue); color: var(--ink); }
        .player-nav button:active { transform: scale(.98); }

        .know { max-width: 820px; padding-top: 52px; }
        .know h2 { font-size: 24px; font-weight: 800; letter-spacing: -.02em; margin: 0 0 16px; }
        .know h3 { font-size: 18px; font-weight: 700; margin: 28px 0 12px; }
        .know-body p, .know-body dd { color: #C2D4CE; font-size: 17.5px; line-height: 1.68; }
        .know-body p { margin: 0 0 16px; }
        .know-body a, .faq a { color: var(--blue); text-underline-offset: 3px; }
        .defs { display: grid; grid-template-columns: max-content minmax(0, 1fr); gap: 14px 28px; margin: 0; }
        .defs dt { color: var(--text); font-weight: 700; font-size: 16.5px; padding-top: 2px; }
        .defs dd { margin: 0; }
        .types { display: grid; grid-template-columns: repeat(auto-fill, minmax(220px, 1fr)); gap: 12px; }
        .type { background: var(--surface); border: 1px solid var(--line-soft); border-radius: 14px; padding: 14px 16px; font-size: 15.5px; color: #C2D4CE; line-height: 1.55; }
        .type b { display: block; color: var(--text); margin-bottom: 3px; }
        .compare { border: 1px solid var(--line); border-radius: 14px; overflow: hidden; font-size: 16px; margin: 0 0 20px; }
        .compare-head, .compare-row { display: grid; grid-template-columns: minmax(0, 1.6fr) 1fr 1fr; gap: 14px; padding: 14px 18px; }
        .compare-head { background: var(--surface-2); color: var(--muted); font-size: 14.5px; font-weight: 700; }
        .compare-row { color: #C2D4CE; }
        .compare-row:nth-child(odd) { background: var(--surface); }
        .compare-row span:first-child { color: var(--text); }
        .compare-row span:last-child { color: var(--blue); font-weight: 600; }

        .pager { display: grid; grid-template-columns: 1fr 1fr; gap: 18px; margin-top: 56px; padding-top: 34px; border-top: 1px solid var(--line-soft); }
        .pg { display: flex; flex-direction: column; gap: 5px; padding: 20px 24px; border: 1px solid var(--line-soft); border-radius: 18px; text-decoration: none; color: inherit; background: var(--surface); transition: border-color .15s, transform .15s; }
        .pg:hover { border-color: var(--blue); transform: translateY(-2px); }
        .pg span { font-size: 14px; color: var(--muted); }
        .pg b { color: var(--text); font-size: 18px; }
        .pg.next { text-align: right; grid-column: 2; }

        .faq-page { max-width: 840px; }
        .faq details summary { font-size: 17.5px; }
        .faq details p { color: #C2D4CE; font-size: 16.5px; line-height: 1.7; }
        .faq details { scroll-margin-top: 84px; border-radius: 12px; }
        .flash { animation: flash 1.4s ease-out; }
        @keyframes flash { 0%, 30% { box-shadow: 0 0 0 2px var(--blue); background: rgba(52,211,153,.08); } 100% { box-shadow: 0 0 0 2px transparent; } }
        @media (prefers-reduced-motion: reduce) { .tap::after { animation: none; } }

        @media (max-width: 980px) {
          .hub-masthead { grid-template-columns: 1fr; padding: 28px 26px; }
          .hub-shell { grid-template-columns: 1fr; }
          .hub-rail { display: none; }
          .cards { grid-template-columns: minmax(0, 1fr); }
          .support-grid { grid-template-columns: minmax(0, 1fr); }
        }
        @media (max-width: 760px) {
          .guide { padding: 4px 16px 20px; }
          .hub-masthead { padding: 24px 20px; border-radius: 22px; margin-bottom: 30px; }
          .hub-sub { font-size: 17.5px; }
          .hub-group { margin-bottom: 42px; }
          .group-head h2 { font-size: 24px; }
          .peek { flex: 0 0 96px; padding: 12px 0 0 12px; }
          .peek img { height: 132px; border-radius: 11px 11px 0 0; }
          .card-body { padding: 14px 16px; }
          .card-body h3 { font-size: 17.5px; }
          .card-body p { font-size: 14.5px; margin-bottom: 10px; }
          .support-strip { padding: 22px 18px; }
          .art-top { flex-direction: column; align-items: stretch; gap: 14px; padding-top: 8px; }
          .art-top .g-search { width: 100%; }
          .g-search:not(.large) .g-hits { left: 0; width: auto; }
          .hit-kind { display: none; }
          .art-head { padding: 22px 0 20px; }
          .player { padding: 22px 18px; border-radius: 18px; }
          .step { grid-template-columns: minmax(0, 1fr); gap: 22px; }
          .step .phone { width: min(250px, 68vw); margin: 0 auto; }
          .step-copy, .player.js .step-copy { text-align: center; padding-bottom: 0; }
          .step-copy p:last-child { margin: 0 auto; font-size: 17px; }
          .player-nav { position: static; margin-top: 22px; }
          .player-nav button { min-width: 0; padding: 11px 18px; }
          .defs { grid-template-columns: minmax(0, 1fr); gap: 3px; }
          .defs dd { margin-bottom: 14px; }
          .compare-head, .compare-row { grid-template-columns: minmax(0, 1.3fr) 1fr 1fr; padding: 12px 14px; font-size: 14.5px; }
          .pager { grid-template-columns: minmax(0, 1fr); }
          .pg.next { grid-column: 1; }
        }
        @media print {
          :root { color-scheme: light; }
          body { background: #fff; color: #111; }
          .header, .hub-rail, .g-search, .player-nav, .pager, .stuck, .support-strip { display: none; }
          .step, .step[hidden] { display: grid !important; break-inside: avoid; grid-template-columns: 160px 1fr; gap: 24px; margin-bottom: 24px; }
          .step-copy { padding: 0 !important; }
          .player { border: 0; padding: 0; }
          .guide, .guide * { color: #111 !important; box-shadow: none !important; }
          .guide a { color: #0B57D0 !important; }
          .type, .compare, .compare-head, .compare-row, .player { background: none !important; border-color: #ccc !important; }
          .path { background: #f2f2f2; color: #111; border-color: #ccc; }
        }
    """
}
