package com.pennywiseai.tracker.data.email

import android.util.Log
import jakarta.mail.AuthenticationFailedException
import jakarta.mail.FetchProfile
import jakarta.mail.Folder
import jakarta.mail.FolderClosedException
import jakarta.mail.Message
import jakarta.mail.MessageRemovedException
import jakarta.mail.MessagingException
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.StoreClosedException
import jakarta.mail.URLName
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.internet.MimePart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.angus.mail.gimap.GmailFolder
import org.eclipse.angus.mail.gimap.GmailMsgIdTerm
import org.eclipse.angus.mail.gimap.GmailRawSearchTerm
import org.eclipse.angus.mail.gimap.GmailSSLStore
import org.eclipse.angus.mail.iap.ConnectionException
import org.eclipse.angus.mail.imap.IMAPFolder
import java.io.IOException
import java.util.Base64
import java.util.Properties
import javax.inject.Inject
import javax.net.ssl.SSLSocketFactory
import org.eclipse.angus.mail.gimap.GmailMessage as ImapMessage

/**
 * Gmail over IMAP with an app password, for phones without Play services. The folder is opened
 * read-only, so mail stays unread and nothing can be changed, and there is no code here that sends.
 */
class ImapGmailSource @Inject constructor(private val passwords: AppPasswordStore) : GmailSource {
    /** Only tests change these. */
    internal var host = "imap.gmail.com"
    internal var port = 993
    internal var trusted: SSLSocketFactory? = null

    override val usesAppPassword = true

    override suspend fun connect(address: String, password: String): AppPasswordResult {
        val login = AppPasswordStore.Login(address.trim(), password.filterNot { it.isWhitespace() || it == '\u00A0' })
        // Not shaped like one: most likely the account's own password, which has no business leaving the phone.
        if ('@' !in login.address || !APP_PASSWORD.matches(login.password)) return AppPasswordResult.REFUSED
        return try {
            open(login) { }
            passwords.save(login)
            AppPasswordResult.CONNECTED
        } catch (e: CancellationException) {
            throw e
        } catch (e: GmailStopped.Refused) {
            AppPasswordResult.REFUSED
        } catch (e: NoAllMailException) {
            AppPasswordResult.NO_ALL_MAIL
        } catch (e: Exception) {
            Log.w("ImapGmailSource", "Couldn't connect", e)
            AppPasswordResult.UNREACHABLE
        }
    }

    override suspend fun read(block: suspend (GmailMailbox) -> Unit): Boolean {
        // Saved but its key is gone (a cleared lock screen can do that): only the user can enter it again.
        open(passwords.load() ?: throw GmailStopped.Refused(), block)
        return true
    }

    // ponytail: Gmail has no way to cancel an app password from here; Settings links to the page that does.
    override suspend fun disconnect() = passwords.clear()

    private suspend fun open(login: AppPasswordStore.Login, block: suspend (GmailMailbox) -> Unit) = withContext(Dispatchers.IO) {
        val session = Session.getInstance(settings())
        // Made directly, not looked up by name: R8 would drop a class only named in a text file.
        val store = GmailSSLStore(session, URLName(PROTOCOL, host, port, null, login.address, null))
        try {
            val folder = stoppedOnFailure {
                store.connect(host, port, login.address, login.password)
                // By what it is, not its name: that is translated ("[Gmail]/Alle Nachrichten").
                val all = store.defaultFolder.list("*").filterIsInstance<IMAPFolder>().firstOrNull { f -> f.attributes.any { it.equals("\\All", ignoreCase = true) } }
                    ?: throw NoAllMailException()
                (all as GmailFolder).apply { open(Folder.READ_ONLY) }
            }
            block(Mailbox(login.address, session, folder))
        } finally {
            runCatching { store.close() }
        }
    }

    private fun settings() = Properties().apply {
        fun set(key: String, value: Any) = setProperty("mail.$PROTOCOL.$key", value.toString())
        set("connectiontimeout", TIMEOUT_MS)
        set("timeout", TIMEOUT_MS)
        set("writetimeout", TIMEOUT_MS)
        set("auth.mechanisms", "PLAIN LOGIN")
        set("peek", true) // a second guard: reading never marks mail as read
        set("partialfetch", false) // whole mail in one go; they're small
        set("ssl.checkserveridentity", true)
        set("ssl.protocols", "TLSv1.2 TLSv1.3")
        trusted?.let { put("mail.$PROTOCOL.ssl.socketFactory", it) }
    }

    /** One connection: callers can ask in parallel, the library answers one at a time. */
    private class Mailbox(private val address: String, private val session: Session, private val folder: GmailFolder) : GmailMailbox {
        private val listed = java.util.concurrent.ConcurrentHashMap<String, ImapMessage>()

        override suspend fun address() = address

        override suspend fun listIds(query: String): List<String> = io {
            val found = folder.search(GmailRawSearchTerm(query))
            folder.fetch(
                found,
                FetchProfile().apply {
                    add(GmailFolder.FetchProfileItem.MSGID)
                    add(FetchProfile.Item.ENVELOPE) // also when it came and how big it is
                }
            )
            found.filterIsInstance<ImapMessage>().sortedByDescending { it.receivedDate }.map { mail -> idOf(mail).also { listed[it] = mail } }
        }

        override suspend fun message(id: String): GmailMessage? = io {
            val mail = listed[id] ?: folder.search(GmailMsgIdTerm(id.toULong(16).toLong())).firstOrNull() as? ImapMessage ?: return@io null
            try {
                if (mail.size > MAX_BYTES) return@io null
                GmailMessage(id, mail.receivedDate.time.toString(), toPart(MimeMessage(session, mail.mimeStream)))
            } catch (e: MessageRemovedException) {
                null
            }
        }

        // The id Gmail's API uses for the same mail: one that failed by one route is found by the other.
        private fun idOf(mail: ImapMessage) = mail.msgId.toULong().toString(16)

        private suspend fun <T> io(call: () -> T): T = withContext(Dispatchers.IO) { stoppedOnFailure(call) }
    }

    private class NoAllMailException : Exception("All Mail is hidden from IMAP")

    companion object {
        /** Where the user makes and removes app passwords. */
        const val APP_PASSWORDS_URL = "https://myaccount.google.com/apppasswords"

        private const val PROTOCOL = "gimaps"
        private val APP_PASSWORD = Regex("[A-Za-z]{16}")
        private const val TIMEOUT_MS = 30_000
        private const val MAX_BYTES = 2 * 1024 * 1024 // an alert is some tens of KB

        // Gmail answers a login with one of these when it is the moment that's wrong, not the password.
        private val TEMPORARY = Regex("UNAVAILABLE|too many|LIMIT|try again|temporar|system error|INUSE", RegexOption.IGNORE_CASE)

        private inline fun <T> stoppedOnFailure(call: () -> T): T = try {
            call()
        } catch (e: AuthenticationFailedException) {
            throw if (TEMPORARY.containsMatchIn(e.message.orEmpty())) GmailStopped.ConnectionLost(e) else GmailStopped.Refused(e)
        } catch (e: MessagingException) {
            if (e is FolderClosedException || e is StoreClosedException || e.cause is IOException || e.cause is ConnectionException) {
                throw GmailStopped.ConnectionLost(e)
            }
            throw e
        } catch (e: IOException) {
            throw GmailStopped.ConnectionLost(e)
        }

        /** The mail in the shape Gmail's API gives, so its text, sender and sender check come from the same code either way. */
        internal fun toPart(part: MimePart): GmailMessage.Part {
            val type = runCatching { jakarta.mail.internet.ContentType(part.contentType).baseType.lowercase() }.getOrDefault("text/plain")
            val isFile = part.fileName != null || part.disposition.equals(Part.ATTACHMENT, ignoreCase = true)
            return GmailMessage.Part(
                mimeType = type,
                headers = part.allHeaders.asSequence().map { GmailMessage.Header(it.name, it.value.orEmpty()) }.toList(),
                body = GmailMessage.Body(
                    if (type.startsWith("text/") && !isFile) Base64.getUrlEncoder().encodeToString(part.inputStream.use { it.readBytes() }) else null
                ),
                parts = if (type.startsWith("multipart/")) {
                    val parts = MimeMultipart(part.dataHandler.dataSource)
                    (0 until parts.count).mapNotNull { (parts.getBodyPart(it) as? MimePart)?.let(::toPart) }
                } else {
                    emptyList()
                },
            )
        }
    }
}
