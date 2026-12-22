package com.example.ui

import com.example.ui.SharedComponents.commonHead
import com.example.ui.SharedComponents.commonStyles
import com.example.ui.SharedComponents.siteFooter
import com.example.ui.SharedComponents.siteHeader
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.html.*
import kotlinx.html.*

/** /privacy: Autocent Privacy Policy matching upstream's clean prose style, tailored for Autocent's features. */
object PrivacyViews {

    suspend fun ApplicationCall.respondPrivacyPage() {
        val appName = BrandConfig.APP_NAME
        respondHtml(HttpStatusCode.OK) {
            lang = "en"
            head {
                commonHead(
                    "Privacy Policy - $appName",
                    "How $appName handles your SMS, emails, local AI, backups, and device permissions.",
                    "/privacy",
                )
                style { unsafe { +commonStyles } }
            }
            body {
                siteHeader()
                div(classes = "container prose") {
                    h1 { +"Privacy Policy" }
                    p { +"Last updated: 22 December 2026" }
                    p {
                        +"$appName is built around keeping your financial data on your device. "
                        +"There is no $appName-operated cloud database, no Pro tier, no ads, and no analytics or telemetry SDKs. "
                        +"Every storage path and network call can be inspected in the "
                        a(href = BrandConfig.REPO_URL) { +"source code" }
                        +"."
                    }

                    h2 { +"What is stored on your device" }
                    p {
                        +"Transactions extracted from SMS, email, app notifications, statements, or manual entry, along with your categories, rules, budgets, goals, notes, and preferences, are stored in a local SQLite database inside Android's private app storage. "
                        +"Uninstalling the app removes local data unless you exported a backup."
                    }

                    h2 { +"SMS and notification access" }
                    p {
                        +"When SMS tracking is enabled, $appName uses read-only SMS permissions to detect bank transaction alerts on your device. "
                        +"It cannot send or modify SMS messages, and personal messages are ignored. "
                        +"Optional notification listener access works the same way for payment apps you choose to track."
                    }

                    h2 { +"Email sync (optional, off by default)" }
                    p {
                        +"If you turn on Email Sync, $appName offers multiple ways to connect your mailbox:"
                    }
                    ul {
                        li {
                            b { +"Google OAuth (Gmail): " }
                            +"Uses read-only Gmail access ("
                            span(classes = "path") { +"gmail.readonly" }
                            +") to fetch bank alert emails directly from Gmail to your device."
                        }
                        li {
                            b { +"IMAP + App Password: " }
                            +"Connects directly to your configured IMAP server. Your optional IMAP password is encrypted on-device using Android Keystore AES-256-GCM, is never shown back in the UI, and is never included in backups."
                        }
                        li {
                            b { +"Self-hosted Email Bridge & ntfy wake-up: " }
                            +"If you run your own Email Bridge server, $appName talks only to the endpoint you configure (secrets are Keystore-encrypted and excluded from backups). Real-time ntfy wake-up listens only for local wake-up broadcasts on your device."
                        }
                    }

                    h2 { +"On-device receipt OCR" }
                    p {
                        +"When you tap Scan receipt on a transaction, $appName reads the photo entirely on your device using Tesseract and a bundled English model. "
                        +"The photo and its extracted text never leave your phone."
                    }

                    h2 { +"Local AI and optional connected AI apps" }
                    p {
                        +"On-device chat uses LiteRT-LM models that you optionally download from Hugging Face. Once downloaded, chat inference runs offline on your phone and chat history stays in your local database."
                    }
                    p {
                        +"If you explicitly turn on AI Access to connect an external AI app (such as Claude or ChatGPT) during a timed session, queried summaries of your transactions, balances, or budgets are sent to the relay you configured and that AI provider under its own privacy policy. You can choose Review & Approve Proposals mode (default) or Read-only mode at any time."
                    }

                    h2 { +"Backups and other optional network calls" }
                    ul {
                        li {
                            b { +"Backups: " }
                            +"Local folder backups, CSV exports, and Beancount exports stay where you save them. Optional AES-256-GCM encrypted backups use your passphrase. Optional Google Drive backup uses "
                            span(classes = "path") { +"drive.file" }
                            +" scope so $appName only sees files it creates."
                        }
                        li {
                            b { +"Exchange rates: " }
                            +"Multi-currency conversion fetches rates from open.er-api.com; only currency codes are requested."
                        }
                        li {
                            b { +"Contacts (optional, off by default): " }
                            +"If enabled, resolves UPI VPAs into names locally on your device."
                        }
                    }

                    h2 { +"No accounts, ads, or Pro tier" }
                    p {
                        +"$appName is completely free and has no Pro version, no subscription billing, no crash-reporting SDKs, no ad networks, and no user tracking."
                    }

                    h2 { +"Changes" }
                    p {
                        +"We may update this Privacy Policy as features change, and this page will reflect the updated date. "
                        +"See also the "
                        a(href = "/terms") { +"Terms of Service" }
                        +"."
                    }

                    h2 { +"Contact" }
                    p {
                        +"Questions or privacy concerns? Open an issue on "
                        a(href = BrandConfig.ISSUES_URL) { +"GitHub" }
                        +"."
                    }
                }
                siteFooter()
            }
        }
    }
}
