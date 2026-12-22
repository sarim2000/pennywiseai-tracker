package com.example.ui

import com.example.ui.SharedComponents.commonHead
import com.example.ui.SharedComponents.commonStyles
import com.example.ui.SharedComponents.siteFooter
import com.example.ui.SharedComponents.siteHeader
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.html.*
import kotlinx.html.*

/** /terms: Autocent Terms of Service matching upstream's clean prose style. */
object TermsViews {

    suspend fun ApplicationCall.respondTermsPage() {
        val appName = BrandConfig.APP_NAME
        respondHtml(HttpStatusCode.OK) {
            lang = "en"
            head {
                commonHead(
                    "Terms of Service - $appName",
                    "The terms for using the $appName app and website.",
                    "/terms",
                )
                style { unsafe { +commonStyles } }
            }
            body {
                siteHeader()
                div(classes = "container prose") {
                    h1 { +"Terms of Service" }
                    p { +"Last updated: 22 December 2026" }
                    p {
                        +"These terms cover the $appName expense tracker app and this website. "
                        +"By using either of them, you agree to these terms. If you don't agree, please don't use them."
                    }

                    h2 { +"What $appName does" }
                    p {
                        +"$appName reads bank SMS, optional connected email alerts (via Gmail OAuth, IMAP, or a self-hosted Email Bridge), and optional payment app notifications on your device to turn them into a record of your transactions. "
                        +"It can also scan receipt photos on-device and answer questions about your spending with optional on-device AI. "
                        +"$appName is completely free with no Pro tier. Your use of $appName must follow the law, and you should only connect accounts and messages you are authorized to access."
                    }

                    h2 { +"Your data and backups" }
                    p {
                        +"Your transactions are stored locally on your device, and you are responsible for keeping your own backups. "
                        +"If you uninstall the app without a backup, your data can't be recovered. Optional IMAP passwords and bridge secrets are encrypted on-device and never included in backups. The "
                        a(href = "/privacy") { +"Privacy Policy" }
                        +" explains what leaves your device and when."
                    }

                    h2 { +"Not financial advice" }
                    p {
                        +"$appName can misread a message, receipt, or email, miss a transaction, or show a wrong total, and AI answers can be wrong. "
                        +"Check anything important with your bank. Nothing in $appName is financial, tax, or legal advice."
                    }

                    h2 { +"Open source" }
                    p {
                        +"The $appName source code is available under the "
                        a(href = BrandConfig.LICENSE_URL) { +"GNU Affero General Public License v3" }
                        +". That license, not these terms, governs your use, modification, and redistribution of the code."
                    }

                    h2 { +"Other services" }
                    p {
                        +"If you connect Gmail, an IMAP server, Google Drive, a self-hosted Email Bridge, or an external AI app (such as Claude or ChatGPT) through AI Access, "
                        +"that service's own terms and privacy policy apply to what it stores or receives."
                    }

                    h2 { +"No warranty and limits on liability" }
                    p {
                        +"$appName is provided \"as is\", without warranties of any kind, and we don't promise that it will always work or be free of errors. "
                        +"To the extent the law allows, we aren't liable for indirect or consequential losses."
                    }

                    h2 { +"Changes" }
                    p {
                        +"We may update these terms, and this page will show the new date. "
                        +"If you keep using $appName after a change, the updated terms apply."
                    }

                    h2 { +"Contact" }
                    p {
                        +"Report bugs or reach out on "
                        a(href = BrandConfig.ISSUES_URL) { +"GitHub" }
                        +"."
                    }
                }
                siteFooter()
            }
        }
    }
}
