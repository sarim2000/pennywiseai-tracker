package com.example.ui

import com.example.ui.SharedComponents.commonHead
import com.example.ui.SharedComponents.commonStyles
import com.example.ui.SharedComponents.siteFooter
import com.example.ui.SharedComponents.siteHeader
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.html.*
import kotlinx.html.*

/** /privacy: the privacy policy URL given to Google for Gmail access. Keep its Gmail section in step with PRIVACY.md. */
object PrivacyViews {

    private const val FULL_POLICY_URL = "https://github.com/sarim2000/pennywiseai-tracker/blob/main/PRIVACY.md"
    private const val SOURCE_URL = "https://github.com/sarim2000/pennywiseai-tracker"
    private const val ISSUES_URL = "https://github.com/sarim2000/pennywiseai-tracker/issues"
    private const val DISCORD_URL = "https://discord.gg/H3xWeMWjKQ"
    private const val GOOGLE_POLICY_URL = "https://developers.google.com/terms/api-services-user-data-policy"
    private const val GOOGLE_ACCESS_URL = "https://myaccount.google.com/connections"

    suspend fun ApplicationCall.respondPrivacyPage() {
        respondHtml(HttpStatusCode.OK) {
            lang = "en"
            head {
                commonHead(
                    "Privacy Policy — PennyWise",
                    "What PennyWise reads, what stays on your phone, and how it uses Gmail if you connect it.",
                    "/privacy",
                )
                style {
                    unsafe {
                        +commonStyles
                        +TermsViews.termsStyles
                    }
                }
            }
            body {
                siteHeader()
                div(classes = "container prose terms") {
                    h1 { +"Privacy Policy" }
                    p(classes = "terms-updated") { +"Last updated: 22 December 2026" }
                    p(classes = "lede") {
                        +"PennyWise is an expense tracker that works on your phone. It reads your bank's messages there and keeps your transactions there. "
                        +"There is no PennyWise account, no ads and no analytics in the app."
                    }

                    h2 { +"What stays on your phone" }
                    p {
                        +"Your transactions, balances, budgets and settings, the bank messages they came from, messages from businesses that the app couldn't read, and your chats with the on-device AI are stored in the app's private storage. "
                        +"Uninstalling the app deletes them. Backups and exports are files you make, and they go only where you save them."
                    }

                    h2 { id = "gmail"; +"Gmail" }
                    p {
                        +"Reading bank alert emails is optional and off until you turn it on. It is being tested and isn't in the public app yet. "
                        +"If you connect Gmail, this is what happens to your Google data."
                    }

                    h3 { +"What PennyWise accesses" }
                    ul(classes = "terms-list") {
                        li {
                            +"Google gives PennyWise read-only access to your Gmail (the "
                            code { +"gmail.readonly" }
                            +" permission). It can't send, change or delete email."
                        }
                        li {
                            +"That permission covers your whole mailbox, because Google has no narrower one that lets an app read alert text. "
                            +"PennyWise searches only for mail from the bank addresses listed in the app and any address you add, and downloads only those emails. It doesn't download attachments."
                        }
                        li { +"It reads your Gmail address, to show you which account is connected." }
                    }

                    h3 { +"How it is used" }
                    p {
                        +"Only to find payments and account balances in those emails and add them to your expense records. The reading is done by the app on your phone. "
                        +"Your phone talks to Google directly, so your email doesn't pass through a PennyWise server."
                    }

                    h3 { +"What is stored" }
                    ul(classes = "terms-list") {
                        li { +"The transaction or balance, and the text of the alert email a transaction came from, so you can check it." }
                        li { +"The text of an email that looks like a payment but couldn't be read, so you can add it yourself." }
                        li { +"Your Gmail address, the senders you added, the time of the last check and whether email reading has ever been on." }
                        li { +"All of this is only on your phone. Google Play services handles the sign-in, and PennyWise never sees your Google password." }
                    }

                    h3 { +"When it is shared" }
                    p {
                        +"PennyWise doesn't sell Google data, use it for ads, use it to judge creditworthiness, or use it to train AI models. "
                        +"None of it is sent to our servers:"
                    }
                    ul(classes = "terms-list") {
                        li {
                            +"AI apps you connect, such as Claude or ChatGPT, don't get the transactions that came from email. "
                            +"Once email reading has been on, they don't get account balances, subscriptions, budget spending or the amount saved in goals linked to transactions either, because email can change those."
                        }
                        li { +"If you report an email that was read wrongly, PennyWise opens an empty GitHub form. Nothing from the email is filled in; you choose what to paste, and the form is public." }
                    }
                    p {
                        +"It leaves your phone only if you do one of these yourself:"
                    }
                    ul(classes = "terms-list") {
                        li { +"Set up a webhook, which sends the data you pick, such as transactions and account balances, to the address you enter." }
                        li { +"Save a backup or an export somewhere outside your phone, or share one." }
                    }

                    h3 { +"How to stop it and delete the data" }
                    ul(classes = "terms-list") {
                        li {
                            +"Turn off \"Read bank alert emails\" in PennyWise. This also removes PennyWise's access at Google. You can remove it from your "
                            a(href = GOOGLE_ACCESS_URL) { +"Google Account" }
                            +" too."
                        }
                        li {
                            +"Transactions already added stay in the app. Deleting one hides it and keeps its record on your phone, so the same message can't add it again. "
                            +"Delete All Transactions removes every transaction, but message text saved with a balance, a subscription or in Unrecognized can remain. Uninstalling the app removes everything."
                        }
                    }

                    h3 { +"Google's Limited Use rules" }
                    p {
                        +"PennyWise's use and transfer of information received from Google APIs will adhere to the "
                        a(href = GOOGLE_POLICY_URL) { +"Google API Services User Data Policy" }
                        +", including the Limited Use requirements."
                    }

                    h2 { +"SMS, notifications and everything else" }
                    p {
                        +"Bank SMS and bank app notifications are read on your phone in the same way. The "
                        a(href = FULL_POLICY_URL) { +"full policy" }
                        +" lists every permission the app asks for and every connection it makes, such as exchange rates and the AI model download."
                    }

                    h2 { +"Children" }
                    p { +"PennyWise isn't directed at children under 13, and we don't knowingly collect information from them." }

                    h2 { +"Changes" }
                    p {
                        +"This page shows the date of its last change. If we want to use Google data in a new way, we'll ask for your consent in the app first."
                    }

                    h2 { +"Contact" }
                    p {
                        +"Reach us on "
                        a(href = DISCORD_URL) { +"Discord" }
                        +" or "
                        a(href = ISSUES_URL) { +"GitHub" }
                        +". PennyWise is open source, so you can check all of this in "
                        a(href = SOURCE_URL) { +"the code" }
                        +"."
                    }
                }
                siteFooter()
            }
        }
    }
}
