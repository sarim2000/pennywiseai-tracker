package com.example.ui

import com.example.ui.SharedComponents.commonHead
import com.example.ui.SharedComponents.commonStyles
import com.example.ui.SharedComponents.siteHeader
import io.ktor.server.application.*
import io.ktor.server.html.*
import kotlinx.html.*

/**
 * Marketing / overview landing page served at `/`.
 * Showcases Autocent's additions first, then flows into the core foundation
 * built by PennyWise, closing with a prominent thank-you card to PennyWise.
 */
object HomeViews {

    private data class FeatureItem(
        val title: String,
        val desc: String,
    )

    private val autocentFeatures: List<FeatureItem> = listOf(
        FeatureItem(
            "Email sync with smart deduplication",
            "Reads bank alerts from Gmail (OAuth 2.0) or IMAP with App Passwords, Direct IMAP IDLE, or a self-hosted Email Bridge with ntfy wake-ups. SMS takes priority when both arrive."
        ),
        FeatureItem(
            "Offline Financial Brain",
            "Tracks Needs, Wants, and Investments across 5 budgeting models, maintains a rolling Wants Wallet, reserves upcoming bills, and protects a 7-month emergency runway."
        ),
        FeatureItem(
            "Can I buy this? purchase checks",
            "Checks any purchase (including 20-4-10 vehicle and 30-30-3 home rules) against your runway and Wants Wallet, showing work-days cost and a 24-month habit check."
        ),
        FeatureItem(
            "Sinking funds & proactive alerts",
            "Plan irregular big expenses as monthly reserves separate from Goals, with optional runway, pacing, idle-cash, milestone, and monthly scorecard alerts."
        ),
        FeatureItem(
            "Beancount import & export",
            "Exports clean double-entry .bean, OpenPGP .bean.gpg, or receipt-bundled .zip ledgers and imports them back with expandable field-level diff previews."
        ),
        FeatureItem(
            "Sensitive data lock & custom PIN",
            "Hide Income, Investments, Balances, and Data & Backup behind biometrics or a Keystore-encrypted 4 to 6 digit App PIN with 15-second auto-relock."
        ),
        FeatureItem(
            "One-way Shake Lock",
            "Locks sensitive figures instantly on a sharp shake or snatch with a haptic pulse. Motion can never unlock them again."
        ),
        FeatureItem(
            "Freeze Periods (immutable history)",
            "Lock reconciled date ranges so SMS/email rescans, rules, imports, Force Resync, and accidental taps cannot edit or delete past records."
        ),
        FeatureItem(
            "Refund & reimbursement links",
            "Link expenses or credits to one or more income entries (even across currencies) so totals reflect true net cost. Surplus counts cleanly as Reimbursement Earnings."
        ),
        FeatureItem(
            "Duplicate clusters",
            "Groups matching SMS, Email, Notification, and UPI alerts behind one main row with a +N badge, letting you Promote as Main or Mark as Non-Duplicate anytime."
        ),
        FeatureItem(
            "Automated backup profiles & Drive OAuth2",
            "Schedule daily, weekly, monthly, quarterly, or custom cron backups to local folders or Google Drive without Google Play Services, with AES-256 encryption and pruning."
        ),
        FeatureItem(
            "Tags Review for Needs vs Wants",
            "Review auto-inherited #Needs and #Wants classifications in one place with quick-flip rows and optional daily, weekly, or monthly midnight reminders."
        ),
        FeatureItem(
            "Purchase locations & map-radius rules",
            "Optionally capture GPS coordinates, pick pins on OpenStreetMap, and trigger Automatic Rules within 50 m to 1 km. Coordinates stay strictly local."
        ),
        FeatureItem(
            "External automation for Tasker & MacroDroid",
            "Create, edit, or delete transactions via broadcast intents protected by an optional Secret Key."
        ),
        FeatureItem(
            "Safe Demo Mode",
            "Explore every feature with 12 months of mock transactions, loans, refunds, duplicates, and Financial Brain data without touching your real database."
        ),
        FeatureItem(
            "Settings search & quick gestures",
            "Search every setting in one bar, long-press Quick Toggles to jump to Appearance or Security, and swipe the bottom bar or action buttons to toggle Normal and Floating mode."
        ),
        FeatureItem(
            "Self-hosted AI relay with PostgreSQL",
            "Run the open-source relay with SQLite or PostgreSQL and inspect exact HTTP status codes and error details whenever a relay request fails."
        ),
    )

    private val baseFeatures: List<FeatureItem> = listOf(
        FeatureItem(
            "185+ banks & wallets across 27 countries",
            "Battle-tested on-device SMS parsing inherited directly from ${BrandConfig.UPSTREAM_NAME}, with zero bank logins and zero servers reading your messages."
        ),
        FeatureItem(
            "Smart analytics & scrollable trends",
            "Track spending by category, merchant, account, tag, or day of week with weekly, monthly, quarterly, and yearly Trends plus a Cumulative running-total graph."
        ),
        FeatureItem(
            "Budgets with daily allowance",
            "Set weekly, monthly, or one-time category limits with custom cycle start days, frozen history, and smart default suggestions."
        ),
        FeatureItem(
            "Subscriptions & recurring cash payments",
            "Track upcoming bills and automatically record scheduled cash payments that never generate a bank SMS."
        ),
        FeatureItem(
            "Lent & borrowed money (Loans)",
            "Track money lent to friends or borrowed, link UPI repayments, handle partial settlements, and keep loans out of spending totals."
        ),
        FeatureItem(
            "Multi-currency & Unified Currency Mode",
            "Every transaction keeps its true currency tag. Rupees and dollars are never blindly added together, with optional unified display conversion."
        ),
        FeatureItem(
            "Automatic rules & category learning",
            "Fix a merchant once and let priority-ordered rules categorize, tag, mark recurring, or apply changes to past transactions automatically."
        ),
        FeatureItem(
            "Split categories, groups & receipts",
            "Split any of the 5 transaction types, collect trips or events into Transaction Groups, and attach image or PDF receipts."
        ),
        FeatureItem(
            "On-device local AI chat",
            "Run Qwen2.5-1.5B, Qwen3-0.6B, or Gemma 3 1B right on your phone to ask spending questions or log entries offline."
        ),
        FeatureItem(
            "Connect Claude, ChatGPT & web dashboard",
            "Timed MCP sessions with Review & Approve proposal staging, Direct Auto-Apply, or Read-only access plus a read-only desktop dashboard."
        ),
        FeatureItem(
            "PDF, Excel & CSV import/export",
            "Import statements from Google Pay, PhonePe, Paytm, slice, ICICI, Excel, or CSV, and export filtered 19-column CSVs anytime."
        ),
        FeatureItem(
            "Widgets, tiles, notifications & contacts",
            "Nine home-screen widgets, Quick Settings tiles, interactive transaction alerts, optional bank app notification listening, and contact name matching for UPI IDs."
        ),
        FeatureItem(
            "100% private, ad-free & open source",
            "No accounts, no trackers, no telemetry SDKs, no Pro paywall, and full AGPL-3.0 source code on GitHub."
        ),
    )

    suspend fun ApplicationCall.respondHomePage() {
        val appName = BrandConfig.APP_NAME
        val upstreamName = BrandConfig.UPSTREAM_NAME
        respondHtml {
            lang = "en"
            head {
                commonHead(
                    pageTitle = "$appName — Private, automated finance tracker for Android",
                    description = "$appName builds on $upstreamName with Email Sync, Financial Brain, Beancount accounting, sensitive data locks, refund links, Freeze Periods, and scheduled backups.",
                    canonicalPath = "/",
                )
                style { unsafe { +commonStyles; +landingStyles } }
            }
            body {
                siteHeader(currentPage = "home")
                main(classes = "lp-wrap") {
                    // ── Hero: Big name + pitch on the left, Logo on the right ──
                    section(classes = "lp-hero") {
                        div(classes = "lp-hero-copy") {
                            span(classes = "lp-eyebrow") { +"Open source · Android · Completely free" }
                            h1 { +appName }
                            p(classes = "lp-lead") {
                                +"More than a finance tracker. $appName reads your bank SMS and emails on-device, thinks ahead with an offline Financial Brain, exports clean Beancount ledgers, locks down sensitive numbers, and packs every automation tool into one private app."
                            }
                            div(classes = "lp-cta") {
                                a(
                                    href = "${BrandConfig.REPO_URL}/releases",
                                    target = "_blank",
                                    classes = "btn btn-primary"
                                ) {
                                    attributes["rel"] = "noopener noreferrer"
                                    +"Download APK"
                                }
                                a(href = "/guide", classes = "btn btn-secondary") {
                                    +"Read the guide"
                                }
                                a(href = "/tools/parse", classes = "btn btn-secondary") {
                                    +"Try SMS/Email Parser"
                                }
                            }
                        }
                        div(classes = "lp-hero-art") {
                            div(classes = "lp-logo-frame") {
                                img(src = "/static/logo.png", alt = "$appName logo")
                            }
                        }
                    }

                    // ── Full Feature Checklist (Autocent first, then PennyWise base) ──
                    section(classes = "lp-features") {
                        div(classes = "lp-sec-head") {
                            h2 { +"Everything you get in one app" }
                            p { +"Built for people who wanted bank SMS tracking, email sync, Beancount, privacy locks, and smart planning without juggling five different apps." }
                        }

                        div(classes = "lp-list-group") {
                            p(classes = "lp-group-label") { +"Added in $appName" }
                            ul(classes = "lp-checklist") {
                                autocentFeatures.forEach { f ->
                                    li {
                                        span(classes = "lp-tick") {
                                            attributes["aria-hidden"] = "true"
                                            +"✓"
                                        }
                                        div {
                                            strong { +f.title }
                                            p { +f.desc }
                                        }
                                    }
                                }
                            }
                        }

                        div(classes = "lp-list-group") {
                            p(classes = "lp-group-label base") { +"Plus everything inherited from $upstreamName" }
                            ul(classes = "lp-checklist") {
                                baseFeatures.forEach { f ->
                                    li {
                                        span(classes = "lp-tick base") {
                                            attributes["aria-hidden"] = "true"
                                            +"✓"
                                        }
                                        div {
                                            strong { +f.title }
                                            p { +f.desc }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // ── Prominent PennyWise Gratitude Card (landing page credit) ──
                    section(classes = "lp-thanks") {
                        div(classes = "lp-thanks-inner") {
                            span(classes = "lp-thanks-kicker") { +"Built on open source" }
                            h2 { +"Thank you, $upstreamName" }
                            p {
                                +"$appName would not exist without $upstreamName. It was the rare open-source GitHub project that already got the hardest parts right: reliable SMS parsing for 185+ banks across 27 countries, a thoughtful Material 3 interface, budgets, subscriptions, loans, analytics, rules, and local AI. Starting from that foundation made it possible to focus on every extra feature power users asked for."
                            }
                            p(classes = "lp-thanks-sub") {
                                +"If you want the original upstream experience, or want to see where $appName began, please check out $upstreamName and support its creator."
                            }
                            div(classes = "lp-thanks-actions") {
                                a(
                                    href = BrandConfig.UPSTREAM_URL,
                                    target = "_blank",
                                    classes = "btn btn-primary"
                                ) {
                                    attributes["rel"] = "noopener noreferrer"
                                    +"Visit $upstreamName"
                                }
                                a(
                                    href = BrandConfig.UPSTREAM_REPO_URL,
                                    target = "_blank",
                                    classes = "btn btn-secondary"
                                ) {
                                    attributes["rel"] = "noopener noreferrer"
                                    +"Original GitHub repo"
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private val landingStyles = """
        .lp-wrap { max-width: 1180px; margin: 0 auto; padding: 14px 24px 88px; }

        /* ── Hero ── */
        .lp-hero {
          display: grid; grid-template-columns: minmax(0, 1.35fr) minmax(260px, 0.8fr);
          gap: 44px; align-items: center;
          padding: 56px 48px; margin: 8px 0 56px; border-radius: 32px;
          background:
            radial-gradient(700px 420px at 8% 0%, rgba(16, 185, 129, 0.24), transparent 62%),
            radial-gradient(520px 380px at 96% 100%, rgba(45, 212, 191, 0.16), transparent 62%),
            var(--surface);
          border: 1px solid var(--line);
          box-shadow: 0 32px 76px -36px rgba(0, 0, 0, 0.9), inset 0 1px 0 rgba(255, 255, 255, 0.08);
        }
        .lp-eyebrow {
          display: inline-block; font-family: var(--mono); font-size: 13px; font-weight: 500;
          letter-spacing: .08em; text-transform: uppercase; color: var(--blue);
          background: rgba(52, 211, 153, 0.12); border: 1px solid var(--line);
          padding: 6px 14px; border-radius: 999px; margin-bottom: 20px;
        }
        .lp-hero h1 {
          font-size: clamp(54px, 7.6vw, 92px); line-height: .96; letter-spacing: -.045em;
          font-weight: 800; margin: 0 0 20px;
          background: linear-gradient(135deg, #ECFDF5 30%, #6EE7B7 75%, #2DD4BF 100%);
          -webkit-background-clip: text; -webkit-text-fill-color: transparent; background-clip: text;
        }
        .lp-lead { font-size: 20.5px; line-height: 1.62; color: #C5D9D2; margin: 0 0 32px; max-width: 52ch; }
        .lp-cta { display: flex; flex-wrap: wrap; gap: 12px; }
        .lp-cta .btn { font-size: 16px; padding: 14px 26px; }

        .lp-hero-art { display: flex; justify-content: center; align-items: center; }
        .lp-logo-frame {
          position: relative; width: min(300px, 100%); aspect-ratio: 1;
          border-radius: 64px; padding: 18px;
          background: radial-gradient(circle at 50% 45%, rgba(52, 211, 153, 0.28), rgba(4, 16, 15, 0.9) 70%);
          border: 1px solid rgba(110, 231, 183, 0.34);
          box-shadow: 0 32px 80px -24px rgba(16, 185, 129, 0.45), inset 0 1px 0 rgba(255, 255, 255, 0.14);
        }
        .lp-logo-frame img { display: block; width: 100%; height: 100%; object-fit: cover; border-radius: 48px; }

        /* ── Feature Checklist ── */
        .lp-features { margin-bottom: 64px; }
        .lp-sec-head { max-width: 720px; margin-bottom: 34px; }
        .lp-sec-head h2 { font-size: clamp(32px, 4vw, 44px); font-weight: 800; letter-spacing: -.035em; margin: 0 0 12px; }
        .lp-sec-head p { font-size: 19px; color: var(--muted); margin: 0; line-height: 1.58; }

        .lp-list-group { margin-bottom: 42px; }
        .lp-group-label {
          display: inline-block; font-family: var(--mono); font-size: 13px; font-weight: 600;
          letter-spacing: .09em; text-transform: uppercase;
          color: #052E16; background: var(--blue);
          padding: 6px 14px; border-radius: 999px; margin: 0 0 20px;
        }
        .lp-group-label.base {
          color: #A7F3D0; background: rgba(52, 211, 153, 0.12); border: 1px solid var(--line);
        }

        .lp-checklist {
          list-style: none; padding: 0; margin: 0;
          display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px;
        }
        .lp-checklist li {
          display: flex; align-items: flex-start; gap: 16px;
          padding: 22px 24px; border-radius: 20px;
          background: var(--surface); border: 1px solid var(--line-soft);
          box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.04);
          transition: border-color .18s, transform .18s, background .18s;
        }
        .lp-checklist li:hover {
          border-color: var(--line); background: var(--surface-2); transform: translateY(-2px);
        }
        .lp-tick {
          flex: 0 0 32px; width: 32px; height: 32px; border-radius: 50%;
          display: flex; align-items: center; justify-content: center;
          background: rgba(52, 211, 153, 0.18); border: 1.5px solid var(--blue);
          color: var(--blue); font-size: 17px; font-weight: 800; line-height: 1; margin-top: 2px;
        }
        .lp-tick.base {
          background: rgba(45, 212, 191, 0.12); border-color: rgba(45, 212, 191, 0.65); color: #5EEAD4;
        }
        .lp-checklist strong { display: block; font-size: 18.5px; font-weight: 750; letter-spacing: -.015em; color: var(--text); margin-bottom: 5px; }
        .lp-checklist p { margin: 0; font-size: 16px; line-height: 1.58; color: #B4C8C1; }

        /* ── Prominent PennyWise Thank-You Section ── */
        .lp-thanks {
          border-radius: 30px; padding: 48px 50px;
          background:
            radial-gradient(640px 320px at 50% 0%, rgba(52, 211, 153, 0.2), transparent 68%),
            linear-gradient(180deg, rgba(16, 26, 23, 0.96), rgba(9, 18, 16, 0.98));
          border: 1.5px solid rgba(52, 211, 153, 0.35);
          box-shadow: 0 28px 68px -32px rgba(16, 185, 129, 0.38), inset 0 1px 0 rgba(255, 255, 255, 0.08);
          text-align: center;
        }
        .lp-thanks-inner { max-width: 780px; margin: 0 auto; }
        .lp-thanks-kicker {
          display: inline-block; font-family: var(--mono); font-size: 13px; letter-spacing: .1em;
          text-transform: uppercase; color: var(--blue); margin-bottom: 14px;
        }
        .lp-thanks h2 {
          font-size: clamp(32px, 4.4vw, 48px); font-weight: 800; letter-spacing: -.035em;
          margin: 0 0 18px; color: var(--text);
        }
        .lp-thanks p { font-size: 18.5px; line-height: 1.68; color: #CBE0D9; margin: 0 0 14px; }
        .lp-thanks p.lp-thanks-sub { color: var(--muted); font-size: 17px; margin-bottom: 28px; }
        .lp-thanks-actions { display: flex; flex-wrap: wrap; justify-content: center; gap: 12px; }
        .lp-thanks-actions .btn { font-size: 16px; padding: 13px 26px; }

        @media (max-width: 900px) {
          .lp-hero { grid-template-columns: 1fr; padding: 36px 28px; text-align: left; }
          .lp-hero-art { order: -1; justify-content: flex-start; }
          .lp-logo-frame { width: 140px; border-radius: 32px; padding: 10px; }
          .lp-logo-frame img { border-radius: 24px; }
          .lp-checklist { grid-template-columns: minmax(0, 1fr); }
        }
        @media (max-width: 640px) {
          .lp-wrap { padding: 8px 16px 60px; }
          .lp-hero { padding: 26px 20px; border-radius: 24px; gap: 24px; margin-bottom: 40px; }
          .lp-lead { font-size: 17.5px; }
          .lp-checklist li { padding: 18px; }
          .lp-checklist strong { font-size: 17px; }
          .lp-checklist p { font-size: 15px; }
          .lp-thanks { padding: 32px 22px; border-radius: 24px; }
          .lp-thanks p { font-size: 16.5px; }
        }
    """
}
