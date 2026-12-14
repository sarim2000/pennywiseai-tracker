package com.pennywiseai.tracker.email.client

import com.pennywiseai.parser.core.email.EmailParserFactory
import com.pennywiseai.parser.core.email.EmailTextExtractor
import com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager
import com.pennywiseai.tracker.email.model.EmailFetchBatch
import com.pennywiseai.tracker.email.model.EmailSourceChannel
import com.pennywiseai.tracker.email.model.FetchedEmail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class GmailProfile(
    val emailAddress: String = "",
    val historyId: String = ""
)

/**
 * Lightweight Gmail REST API v1 client backed by [OkHttpClient] and
 * [GoogleDriveOAuthManager] tokens. Zero Google Play Services dependency.
 */
@Singleton
class GmailApiClient @Inject constructor(
    private val oAuthManager: GoogleDriveOAuthManager,
    private val okHttpClient: OkHttpClient
) {
    private val baseUrl: String = DEFAULT_BASE_URL
    private val json = Json { ignoreUnknownKeys = true }

    internal constructor(
        oAuthManager: GoogleDriveOAuthManager,
        okHttpClient: OkHttpClient,
        baseUrlOverride: String
    ) : this(oAuthManager, okHttpClient) {
        testBaseUrl = baseUrlOverride.trimEnd('/')
    }

    private var testBaseUrl: String? = null
    internal var senderFiltersProvider: () -> List<String> = { EmailParserFactory.getSupportedSenderFilters() }
    private fun apiBase(): String = testBaseUrl ?: baseUrl

    suspend fun fetchProfile(): Result<GmailProfile> = withContext(Dispatchers.IO) {
        executeAuthorizedGet("${apiBase()}/profile").mapCatching { body ->
            json.decodeFromString<GmailProfile>(body)
        }
    }

    suspend fun fetchNewMessages(lastHistoryId: String?): Result<EmailFetchBatch> = withContext(Dispatchers.IO) {
        if (lastHistoryId.isNullOrBlank()) {
            return@withContext fetchBaselineBatch(resetOccurred = false)
        }

        val messageIds = linkedSetOf<String>()
        var pageToken: String? = null
        var latestHistoryId: String? = lastHistoryId
        var pages = 0

        while (pages < MAX_HISTORY_PAGES) {
            pages++
            val url = buildString {
                append("${apiBase()}/history")
                append("?startHistoryId=").append(URLEncoder.encode(lastHistoryId, "UTF-8"))
                append("&historyTypes=messageAdded")
                if (!pageToken.isNullOrBlank()) {
                    append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
                }
            }
            val response = executeAuthorizedGetWithStatus(url)
            if (response.code == 404) {
                return@withContext fetchBaselineBatch(resetOccurred = true)
            }
            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception(formatApiError(response.code, response.body)))
            }

            val historyDto = json.decodeFromString<GmailHistoryResponseDto>(response.body)
            historyDto.historyId?.takeIf { it.isNotBlank() }?.let { latestHistoryId = it }

            historyDto.history.forEach { entry ->
                entry.messagesAdded.forEach { added ->
                    val id = added.message?.id.orEmpty()
                    if (id.isNotBlank()) {
                        messageIds.add(id)
                    }
                }
            }

            pageToken = historyDto.nextPageToken?.takeIf { it.isNotBlank() }
            if (pageToken == null) break
        }

        val senderFilters = senderFiltersProvider()
        val senderQuery = buildInboxSenderQuery(senderFilters)
        if (messageIds.isEmpty() || senderQuery == null) {
            return@withContext Result.success(
                EmailFetchBatch(
                    emails = emptyList(),
                    nextCursor = latestHistoryId,
                    resetOccurred = false
                )
            )
        }

        val matchingNewIds = filterMessageIdsByServerQuery(senderQuery, messageIds)
        val fetched = fetchMessagesConcurrently(
            ids = matchingNewIds.take(MAX_MESSAGES_PER_SYNC),
            senderFilters = senderFilters
        )

        Result.success(
            EmailFetchBatch(
                emails = fetched,
                nextCursor = latestHistoryId,
                resetOccurred = false
            )
        )
    }

    suspend fun rescanMessages(
        sinceMillis: Long?,
        onProgress: suspend (processed: Int, total: Int) -> Unit = { _, _ -> }
    ): Result<EmailFetchBatch> = executeRescan(sinceMillis = sinceMillis, allSenders = false, onProgress = onProgress)

    suspend fun rescanAllInboxMessages(
        sinceMillis: Long?,
        onProgress: suspend (processed: Int, total: Int) -> Unit = { _, _ -> }
    ): Result<EmailFetchBatch> = executeRescan(sinceMillis = sinceMillis, allSenders = true, onProgress = onProgress)

    private suspend fun executeRescan(
        sinceMillis: Long?,
        allSenders: Boolean,
        onProgress: suspend (processed: Int, total: Int) -> Unit
    ): Result<EmailFetchBatch> = withContext(Dispatchers.IO) {
        val profile = fetchProfile().getOrElse { return@withContext Result.failure(it) }
        val senderFilters = if (allSenders) emptyList() else senderFiltersProvider()
        val query = if (allSenders) {
            buildAllInboxQuery(sinceMillis)
        } else {
            buildInboxSenderQuery(senderFilters, sinceMillis)
        }
        if (query == null) {
            onProgress(0, 0)
            return@withContext Result.success(
                EmailFetchBatch(
                    emails = emptyList(),
                    nextCursor = profile.historyId.ifBlank { null },
                    resetOccurred = true
                )
            )
        }

        val maxMessages = if (allSenders) ALL_SENDERS_MAX_RESCAN_MESSAGES else MAX_RESCAN_MESSAGES
        val maxPages = if (allSenders) ALL_SENDERS_MAX_RESCAN_PAGES else MAX_RESCAN_PAGES
        val messageIds = mutableListOf<String>()
        var pageToken: String? = null
        var pages = 0
        while (pages < maxPages && messageIds.size < maxMessages) {
            pages++
            val url = buildString {
                append("${apiBase()}/messages")
                append("?maxResults=100")
                append("&q=").append(URLEncoder.encode(query, "UTF-8"))
                if (!pageToken.isNullOrBlank()) {
                    append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
                }
            }
            val listBody = executeAuthorizedGet(url).getOrElse { return@withContext Result.failure(it) }
            val listDto = json.decodeFromString<GmailMessageListDto>(listBody)
            listDto.messages.forEach { ref ->
                ref.id?.takeIf { it.isNotBlank() }?.let { messageIds.add(it) }
            }
            pageToken = listDto.nextPageToken?.takeIf { it.isNotBlank() }
            if (pageToken == null) break
        }

        val targetIds = messageIds.distinct().take(maxMessages)
        val total = targetIds.size
        onProgress(0, total)
        val emails = fetchMessagesConcurrently(
            ids = targetIds,
            senderFilters = senderFilters,
            filterBySender = !allSenders,
            onProgress = onProgress
        )

        Result.success(
            EmailFetchBatch(
                emails = emails,
                nextCursor = profile.historyId.ifBlank { null },
                resetOccurred = true
            )
        )
    }

    private suspend fun fetchBaselineBatch(resetOccurred: Boolean): Result<EmailFetchBatch> {
        val profile = fetchProfile().getOrElse { return Result.failure(it) }
        val senderFilters = senderFiltersProvider()
        val query = buildInboxSenderQuery(senderFilters)
            ?: return Result.success(
                EmailFetchBatch(
                    emails = emptyList(),
                    nextCursor = profile.historyId.ifBlank { null },
                    resetOccurred = resetOccurred
                )
            )
        val listUrl = "${apiBase()}/messages?maxResults=$BASELINE_FETCH_LIMIT&q=${URLEncoder.encode(query, "UTF-8")}"
        val listBody = executeAuthorizedGet(listUrl).getOrElse { return Result.failure(it) }
        val listDto = json.decodeFromString<GmailMessageListDto>(listBody)
        val emails = fetchMessagesConcurrently(
            ids = listDto.messages.mapNotNull { it.id?.takeIf(String::isNotBlank) },
            senderFilters = senderFilters
        )
        return Result.success(
            EmailFetchBatch(
                emails = emails,
                nextCursor = profile.historyId.ifBlank { null },
                resetOccurred = resetOccurred
            )
        )
    }

    private suspend fun filterMessageIdsByServerQuery(
        senderQuery: String,
        candidateIds: Set<String>
    ): List<String> {
        val matched = linkedSetOf<String>()
        var pageToken: String? = null
        var pages = 0
        while (pages < MAX_INCREMENTAL_SEARCH_PAGES && matched.size < candidateIds.size) {
            pages++
            val url = buildString {
                append("${apiBase()}/messages")
                append("?maxResults=100")
                append("&q=").append(URLEncoder.encode(senderQuery, "UTF-8"))
                if (!pageToken.isNullOrBlank()) {
                    append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
                }
            }
            val listBody = executeAuthorizedGet(url).getOrNull() ?: break
            val listDto = json.decodeFromString<GmailMessageListDto>(listBody)
            listDto.messages.forEach { ref ->
                val id = ref.id.orEmpty()
                if (id in candidateIds) {
                    matched.add(id)
                }
            }
            pageToken = listDto.nextPageToken?.takeIf { it.isNotBlank() }
            if (pageToken == null) break
        }
        return matched.toList()
    }

    private suspend fun fetchMessagesConcurrently(
        ids: List<String>,
        senderFilters: List<String>,
        filterBySender: Boolean = true,
        onProgress: suspend (processed: Int, total: Int) -> Unit = { _, _ -> }
    ): List<FetchedEmail> {
        if (ids.isEmpty()) return emptyList()
        val total = ids.size
        val workerCount = FETCH_CONCURRENCY.coerceAtMost(total)
        val results = AtomicReferenceArray<FetchedEmail?>(total)
        val nextIndex = AtomicInteger(0)
        val completed = AtomicInteger(0)
        val progressMutex = Mutex()

        coroutineScope {
            val workers = (0 until workerCount).map {
                launch(Dispatchers.IO) {
                    while (true) {
                        val idx = nextIndex.getAndIncrement()
                        if (idx >= total) break
                        val fetched = fetchMessage(ids[idx]).getOrNull()
                            ?.takeIf { !filterBySender || senderMatchesFilters(it.sender, senderFilters) }
                        results.set(idx, fetched)
                        val done = completed.incrementAndGet()
                        progressMutex.withLock {
                            onProgress(done, total)
                        }
                    }
                }
            }
            workers.joinAll()
        }

        return buildList(total) {
            for (i in 0 until total) {
                results.get(i)?.let(::add)
            }
        }
    }

    suspend fun fetchMessage(messageId: String): Result<FetchedEmail> = withContext(Dispatchers.IO) {
        val url = "${apiBase()}/messages/${URLEncoder.encode(messageId, "UTF-8")}?format=full"
        executeAuthorizedGet(url).mapCatching { body ->
            val dto = json.decodeFromString<GmailMessageDto>(body)
            var sender = ""
            var subject = ""
            dto.payload?.headers.orEmpty().forEach { h ->
                when (h.name.lowercase()) {
                    "from" -> sender = h.value
                    "subject" -> subject = h.value
                }
            }
            val receivedAt = dto.internalDate?.toLongOrNull() ?: System.currentTimeMillis()
            val extractedBody = extractBodyText(dto.payload) ?: dto.snippet.orEmpty()
            FetchedEmail(
                externalId = "gmail:$messageId",
                sourceChannel = EmailSourceChannel.GMAIL_OAUTH,
                sender = sender,
                subject = subject,
                bodyText = extractedBody,
                receivedAtMillis = receivedAt
            )
        }
    }

    private fun extractBodyText(part: GmailPartDto?): String? {
        part ?: return null
        val mimeType = part.mimeType.orEmpty().lowercase()
        val bodyData = part.body?.data.orEmpty()

        if (mimeType == "text/plain" && bodyData.isNotBlank()) {
            return decodeBase64Url(bodyData)
        }

        val parts = part.parts.orEmpty()
        if (parts.isNotEmpty()) {
            for (child in parts) {
                if (child.mimeType.equals("text/plain", ignoreCase = true)) {
                    val text = extractBodyText(child)
                    if (!text.isNullOrBlank()) return text
                }
            }
            for (child in parts) {
                val nested = extractBodyText(child)
                if (!nested.isNullOrBlank()) return nested
            }
        }

        if (bodyData.isNotBlank()) {
            return decodeBase64Url(bodyData)
        }
        return null
    }

    private fun decodeBase64Url(encoded: String): String? {
        return runCatching {
            val normalized = encoded.replace('-', '+').replace('_', '/')
            val padded = normalized.padEnd((normalized.length + 3) / 4 * 4, '=')
            String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
        }.getOrNull()
    }

    private suspend fun executeAuthorizedGet(url: String): Result<String> {
        val res = executeAuthorizedGetWithStatus(url)
        return if (res.isSuccessful) {
            Result.success(res.body)
        } else {
            Result.failure(Exception(formatApiError(res.code, res.body)))
        }
    }

    private suspend fun executeAuthorizedGetWithStatus(url: String): HttpResult {
        var token = oAuthManager.getValidAccessToken()
            ?: return HttpResult(401, false, "Google OAuth is not connected or token could not be refreshed")

        var result = performGet(url, token)
        if (result.code == 401) {
            token = oAuthManager.getValidAccessToken(forceRefresh = true) ?: return result
            result = performGet(url, token)
        }
        return result
    }

    private fun performGet(url: String, token: String): HttpResult {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        return okHttpClient.newCall(request).execute().use { res ->
            HttpResult(res.code, res.isSuccessful, res.body.string())
        }
    }

    private fun formatApiError(code: Int, body: String): String {
        return when (code) {
            401 -> "Google OAuth token rejected (401). Please reconnect your Google account."
            403 -> if (body.contains("insufficientPermissions", ignoreCase = true) ||
                body.contains("ACCESS_TOKEN_SCOPE_INSUFFICIENT", ignoreCase = true)
            ) {
                "Gmail read permission not granted. Reconnect Google OAuth to grant Gmail access."
            } else {
                "Gmail API permission denied (403)."
            }
            else -> "Gmail API error ($code)"
        }
    }

    private data class HttpResult(val code: Int, val isSuccessful: Boolean, val body: String)

    @Serializable
    private data class GmailHistoryResponseDto(
        val historyId: String? = null,
        val nextPageToken: String? = null,
        val history: List<GmailHistoryEntryDto> = emptyList()
    )

    @Serializable
    private data class GmailHistoryEntryDto(
        val messagesAdded: List<GmailHistoryAddedDto> = emptyList()
    )

    @Serializable
    private data class GmailHistoryAddedDto(
        val message: GmailMessageRefDto? = null
    )

    @Serializable
    private data class GmailMessageListDto(
        val messages: List<GmailMessageRefDto> = emptyList(),
        val nextPageToken: String? = null
    )

    @Serializable
    private data class GmailMessageRefDto(
        val id: String? = null
    )

    @Serializable
    private data class GmailMessageDto(
        val id: String? = null,
        val internalDate: String? = null,
        val snippet: String? = null,
        val payload: GmailPartDto? = null
    )

    @Serializable
    private data class GmailPartDto(
        val mimeType: String? = null,
        val headers: List<GmailHeaderDto>? = null,
        val body: GmailBodyDto? = null,
        val parts: List<GmailPartDto>? = null
    )

    @Serializable
    private data class GmailHeaderDto(
        val name: String = "",
        val value: String = ""
    )

    @Serializable
    private data class GmailBodyDto(
        val data: String? = null
    )

    companion object {
        private const val DEFAULT_BASE_URL = "https://gmail.googleapis.com/gmail/v1/users/me"
        private const val BASELINE_FETCH_LIMIT = 15
        private const val MAX_MESSAGES_PER_SYNC = 40
        private const val MAX_HISTORY_PAGES = 5
        private const val MAX_INCREMENTAL_SEARCH_PAGES = 5
        private const val MAX_RESCAN_PAGES = 10
        private const val MAX_RESCAN_MESSAGES = 500
        private const val ALL_SENDERS_MAX_RESCAN_PAGES = 20
        private const val ALL_SENDERS_MAX_RESCAN_MESSAGES = 1000
        private const val FETCH_CONCURRENCY = 8

        /** Query spanning all inbox emails within [sinceMillis] when user requests an unscoped discovery scan. */
        internal fun buildAllInboxQuery(sinceMillis: Long? = null): String = buildString {
            append("in:inbox")
            if (sinceMillis != null) {
                append(" after:").append(sinceMillis / 1000L)
            }
        }

        /**
         * Builds a Gmail search query scoped to supported bank senders (never an unscoped `get all`
         * query). Returns `null` when no sender filters are registered.
         */
        internal fun buildInboxSenderQuery(
            senderFilters: List<String>,
            sinceMillis: Long? = null
        ): String? {
            val normalized = senderFilters.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (normalized.isEmpty()) return null
            val fromClause = if (normalized.size == 1) {
                "from:${normalized.first()}"
            } else {
                normalized.joinToString(prefix = "(", postfix = ")", separator = " OR ") { "from:$it" }
            }
            return buildString {
                append("in:inbox ")
                append(fromClause)
                if (sinceMillis != null) {
                    append(" after:").append(sinceMillis / 1000L)
                }
            }
        }

        internal fun senderMatchesFilters(sender: String, senderFilters: List<String>): Boolean {
            if (sender.isBlank()) return false
            val decoded = EmailTextExtractor.decodeRfc2047(sender).trim().lowercase()
            return senderFilters.any { filter ->
                val normFilter = filter.trim().lowercase()
                normFilter.isNotEmpty() && decoded.contains(normFilter)
            }
        }
    }
}
