package com.example.ui

import com.example.ui.SharedComponents.commonHead
import com.example.ui.SharedComponents.commonStyles
import com.example.ui.SharedComponents.siteFooter
import com.example.ui.SharedComponents.siteHeader
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.html.*
import kotlinx.html.*

/** /terms: the Terms of Service URL. */
object TermsViews {

    suspend fun ApplicationCall.respondTermsPage() {
        val appName = BrandConfig.APP_NAME
        respondHtml(HttpStatusCode.OK) {
            lang = "en"
            head {
                commonHead(
                    "Terms of Service — $appName",
                    "The terms for using the $appName app and website.",
                    "/terms",
                )
                style { unsafe { +commonStyles } }
            }
            body {
                siteHeader()
                div(classes = "container prose") {
                    h1 { +"Terms of Service" }
                    p { +"Last updated: 6 November 2026" }
                    p {
                        +"These terms cover the $appName expense tracker app and this website. "
                        +"By using either of them, you agree to these terms. If you don't agree, please don't use them."
                    }

                    h2 { +"What $appName does" }
                    p {
                        +"$appName reads bank SMS on your device and turns them into a record of your transactions. "
                        +"It can also answer questions about your spending with on-device AI. Your use of $appName must follow the law, "
                        +"and you should only use it with messages and accounts that you are allowed to access."
                    }

                    h2 { +"Your data" }
                    p {
                        +"Your transactions are stored on your device, and you are responsible for keeping your own backups. "
                        +"If you delete the app without a backup, your data can't be recovered. The "
                        a(href = BrandConfig.PRIVACY_URL) { +"Privacy Policy" }
                        +" explains what leaves your device and when."
                    }

                    h2 { +"Not financial advice" }
                    p {
                        +"$appName can misread a message, miss a transaction or show a wrong total, and AI answers can be wrong. "
                        +"Check anything important with your bank. Nothing in $appName is financial, tax or legal advice."
                    }

                    h2 { +"Open source" }
                    p {
                        +"The $appName source code is available under the "
                        a(href = BrandConfig.LICENSE_URL) { +"GNU Affero General Public License v3" }
                        +". That license, not these terms, governs your use of the code."
                    }

                    h2 { +"Other services" }
                    p {
                        +"If you connect an AI app such as Claude or ChatGPT, or use another outside service with $appName, "
                        +"that service's own terms and privacy policy apply to what it receives."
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
                        +"Reach us on "
                        a(href = BrandConfig.ISSUES_URL) { +"GitHub" }
                        +"."
                    }
                }
                siteFooter()
            }
        }
    }
}
