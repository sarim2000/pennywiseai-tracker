package com.pennywiseai.tracker.email.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.tracker.domain.smsimport.SmsScanRecord
import com.pennywiseai.tracker.email.model.ConnectionMode
import com.pennywiseai.tracker.email.model.EmailBridgeConfigSnapshot
import com.pennywiseai.tracker.email.model.EmailPreview
import com.pennywiseai.tracker.email.model.EmailScanPeriodConfig
import com.pennywiseai.tracker.email.model.EmailSyncStatus
import com.pennywiseai.tracker.email.model.EmailSyncStrategy
import com.pennywiseai.tracker.email.model.ImapConfigSnapshot
import com.pennywiseai.tracker.email.model.NtfyConfigSnapshot
import com.pennywiseai.tracker.email.security.KeystoreSecretBox
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.emailSyncDataStore: DataStore<Preferences> by preferencesDataStore(name = "email_sync_prefs")

/**
 * Persists email connection settings, Keystore-sealed credentials, sync cursors,
 * and bounded diagnostic previews outside of [BackupModels].
 *
 * Sealed passwords/tokens are write-only to the UI: public flows expose only
 * boolean presence flags (`hasPassword` / `hasToken`), never the secrets themselves.
 */
@Singleton
class EmailPreferencesStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secretBox: KeystoreSecretBox
) {
    private val json = Json { ignoreUnknownKeys = true }

    val connectionModeFlow: Flow<ConnectionMode> = context.emailSyncDataStore.data.map { prefs ->
        prefs[KEY_CONNECTION_MODE]?.let { name ->
            runCatching { ConnectionMode.valueOf(name) }.getOrNull()
        } ?: ConnectionMode.NONE
    }

    val syncStrategyFlow: Flow<EmailSyncStrategy> = context.emailSyncDataStore.data.map { prefs ->
        when (val name = prefs[KEY_SYNC_STRATEGY]) {
            null -> EmailSyncStrategy.DIRECT_POLLING
            LEGACY_STRATEGY_RELAY_URL -> EmailSyncStrategy.EMAIL_BRIDGE
            else -> runCatching { EmailSyncStrategy.valueOf(name) }.getOrNull() ?: EmailSyncStrategy.DIRECT_POLLING
        }
    }

    val pollingIntervalMinutesFlow: Flow<Int> = context.emailSyncDataStore.data.map { prefs ->
        prefs[KEY_POLLING_INTERVAL_MIN] ?: DEFAULT_POLLING_MINUTES
    }

    val syncOnAppOpenFlow: Flow<Boolean> = context.emailSyncDataStore.data.map { prefs ->
        prefs[KEY_SYNC_ON_APP_OPEN] ?: true
    }

    val emailTrackingEnabledFlow: Flow<Boolean> = context.emailSyncDataStore.data.map { prefs ->
        val explicit = prefs[KEY_EMAIL_TRACKING_ENABLED]
        if (explicit != null) {
            explicit
        } else {
            val mode = prefs[KEY_CONNECTION_MODE]?.let { runCatching { ConnectionMode.valueOf(it) }.getOrNull() }
            val bridgeConfigured = !(prefs[KEY_BRIDGE_BASE_URL] ?: prefs[LEGACY_KEY_RELAY_BASE_URL]).isNullOrBlank()
            (mode != null && mode != ConnectionMode.NONE) || bridgeConfigured
        }
    }

    val imapConfigFlow: Flow<ImapConfigSnapshot> = context.emailSyncDataStore.data.map { prefs ->
        ImapConfigSnapshot(
            email = prefs[KEY_IMAP_EMAIL].orEmpty(),
            host = prefs[KEY_IMAP_HOST]?.ifBlank { null } ?: ImapConfigSnapshot.DEFAULT_IMAP_HOST,
            port = prefs[KEY_IMAP_PORT]?.takeIf { it in 1..65535 } ?: ImapConfigSnapshot.DEFAULT_IMAP_PORT,
            hasPassword = !prefs[KEY_IMAP_PASSWORD_SEALED].isNullOrBlank()
        )
    }

    val bridgeConfigFlow: Flow<EmailBridgeConfigSnapshot> = context.emailSyncDataStore.data.map { prefs ->
        EmailBridgeConfigSnapshot(
            baseUrl = (prefs[KEY_BRIDGE_BASE_URL] ?: prefs[LEGACY_KEY_RELAY_BASE_URL]).orEmpty(),
            hasToken = !prefs[KEY_BRIDGE_TOKEN_SEALED].isNullOrBlank() ||
                !prefs[LEGACY_KEY_RELAY_TOKEN_SEALED].isNullOrBlank()
        )
    }

    val ntfyConfigFlow: Flow<NtfyConfigSnapshot> = context.emailSyncDataStore.data.map { prefs ->
        NtfyConfigSnapshot(
            topic = prefs[KEY_NTFY_TOPIC].orEmpty(),
            hasSecret = !prefs[KEY_NTFY_SECRET_SEALED].isNullOrBlank()
        )
    }

    val syncStatusFlow: Flow<EmailSyncStatus> = context.emailSyncDataStore.data.map { prefs ->
        EmailSyncStatus(
            lastSyncAtMillis = prefs[KEY_LAST_SYNC_AT],
            lastSyncError = prefs[KEY_LAST_SYNC_ERROR],
            lastFetchedCount = prefs[KEY_LAST_FETCHED_COUNT] ?: 0
        )
    }

    val recentPreviewsFlow: Flow<List<EmailPreview>> = context.emailSyncDataStore.data.map { prefs ->
        decodePreviews(prefs[KEY_RECENT_PREVIEWS_JSON])
    }

    val lastEmailScanRecordFlow: Flow<SmsScanRecord?> = context.emailSyncDataStore.data.map { prefs ->
        SmsScanRecord.fromJson(prefs[KEY_EMAIL_SCAN_RECORD_JSON])
    }

    val lastLiveEmailAtFlow: Flow<Long?> = context.emailSyncDataStore.data.map { prefs ->
        prefs[KEY_LAST_LIVE_EMAIL_AT]
    }

    val emailScanPeriodFlow: Flow<EmailScanPeriodConfig> = context.emailSyncDataStore.data.map { prefs ->
        EmailScanPeriodConfig(
            scanMonths = prefs[KEY_EMAIL_SCAN_MONTHS] ?: 3,
            allTime = prefs[KEY_EMAIL_SCAN_ALL_TIME] ?: false,
            useCustomDate = prefs[KEY_EMAIL_SCAN_USE_CUSTOM_DATE] ?: false,
            customDateMillis = prefs[KEY_EMAIL_SCAN_CUSTOM_DATE]
        )
    }

    suspend fun getConnectionMode(): ConnectionMode = connectionModeFlow.first()
    suspend fun getSyncStrategy(): EmailSyncStrategy = syncStrategyFlow.first()
    suspend fun getPollingIntervalMinutes(): Int = pollingIntervalMinutesFlow.first()
    suspend fun isSyncOnAppOpen(): Boolean = syncOnAppOpenFlow.first()
    suspend fun isEmailTrackingEnabled(): Boolean = emailTrackingEnabledFlow.first()
    suspend fun getImapConfig(): ImapConfigSnapshot = imapConfigFlow.first()
    suspend fun getBridgeConfig(): EmailBridgeConfigSnapshot = bridgeConfigFlow.first()
    suspend fun getNtfyConfig(): NtfyConfigSnapshot = ntfyConfigFlow.first()
    suspend fun getEmailScanPeriod(): EmailScanPeriodConfig = emailScanPeriodFlow.first()

    suspend fun setEmailScanMonths(months: Int) {
        context.emailSyncDataStore.edit { prefs ->
            prefs[KEY_EMAIL_SCAN_MONTHS] = months.coerceAtLeast(1)
            prefs[KEY_EMAIL_SCAN_USE_CUSTOM_DATE] = false
        }
    }

    suspend fun setEmailScanAllTime(allTime: Boolean) {
        context.emailSyncDataStore.edit { prefs ->
            prefs[KEY_EMAIL_SCAN_ALL_TIME] = allTime
            if (allTime) {
                prefs[KEY_EMAIL_SCAN_USE_CUSTOM_DATE] = false
            }
        }
    }

    suspend fun setEmailTrackingEnabled(enabled: Boolean) {
        context.emailSyncDataStore.edit { prefs ->
            prefs[KEY_EMAIL_TRACKING_ENABLED] = enabled
        }
    }

    suspend fun setEmailScanCustomDate(dateMillis: Long?) {
        context.emailSyncDataStore.edit { prefs ->
            if (dateMillis == null) {
                prefs.remove(KEY_EMAIL_SCAN_CUSTOM_DATE)
                prefs[KEY_EMAIL_SCAN_USE_CUSTOM_DATE] = false
            } else {
                prefs[KEY_EMAIL_SCAN_CUSTOM_DATE] = dateMillis
                prefs[KEY_EMAIL_SCAN_USE_CUSTOM_DATE] = true
                prefs[KEY_EMAIL_SCAN_ALL_TIME] = false
            }
        }
    }

    suspend fun setConnectionMode(mode: ConnectionMode) {
        context.emailSyncDataStore.edit { it[KEY_CONNECTION_MODE] = mode.name }
    }

    suspend fun setSyncStrategy(strategy: EmailSyncStrategy) {
        context.emailSyncDataStore.edit { it[KEY_SYNC_STRATEGY] = strategy.name }
    }

    suspend fun setPollingIntervalMinutes(minutes: Int) {
        context.emailSyncDataStore.edit { it[KEY_POLLING_INTERVAL_MIN] = minutes.coerceAtLeast(0) }
    }

    suspend fun setSyncOnAppOpen(enabled: Boolean) {
        context.emailSyncDataStore.edit { it[KEY_SYNC_ON_APP_OPEN] = enabled }
    }

    suspend fun saveImapCredentials(
        email: String,
        plainPassword: String?,
        host: String,
        port: Int
    ) {
        val sealed = plainPassword?.takeIf { it.isNotEmpty() }?.let {
            secretBox.seal(KeystoreSecretBox.ALIAS_IMAP_PASSWORD, it)
        }
        context.emailSyncDataStore.edit { prefs ->
            prefs[KEY_IMAP_EMAIL] = email.trim()
            prefs[KEY_IMAP_HOST] = host.trim().ifBlank { ImapConfigSnapshot.DEFAULT_IMAP_HOST }
            prefs[KEY_IMAP_PORT] = port.takeIf { it in 1..65535 } ?: ImapConfigSnapshot.DEFAULT_IMAP_PORT
            if (sealed != null) {
                prefs[KEY_IMAP_PASSWORD_SEALED] = sealed
            }
        }
    }

    /** Decrypts IMAP password strictly for internal IMAP socket authentication. */
    internal suspend fun readImapPassword(): String? {
        val sealed = context.emailSyncDataStore.data.first()[KEY_IMAP_PASSWORD_SEALED] ?: return null
        return secretBox.open(KeystoreSecretBox.ALIAS_IMAP_PASSWORD, sealed)
    }

    suspend fun clearImapCredentials() {
        secretBox.deleteKey(KeystoreSecretBox.ALIAS_IMAP_PASSWORD)
        context.emailSyncDataStore.edit { prefs ->
            prefs.remove(KEY_IMAP_EMAIL)
            prefs.remove(KEY_IMAP_HOST)
            prefs.remove(KEY_IMAP_PORT)
            prefs.remove(KEY_IMAP_PASSWORD_SEALED)
            prefs.remove(KEY_IMAP_UID_VALIDITY)
            prefs.remove(KEY_IMAP_LAST_UID)
        }
    }

    suspend fun saveBridgeConfig(baseUrl: String, plainToken: String?) {
        val sealed = plainToken?.takeIf { it.isNotBlank() }?.let {
            secretBox.seal(KeystoreSecretBox.ALIAS_BRIDGE_TOKEN, it.trim())
        }
        context.emailSyncDataStore.edit { prefs ->
            prefs[KEY_BRIDGE_BASE_URL] = baseUrl.trim().trimEnd('/')
            prefs.remove(LEGACY_KEY_RELAY_BASE_URL)
            if (sealed != null) {
                prefs[KEY_BRIDGE_TOKEN_SEALED] = sealed
                prefs.remove(LEGACY_KEY_RELAY_TOKEN_SEALED)
            }
        }
    }

    suspend fun clearBridgeToken() {
        secretBox.deleteKey(KeystoreSecretBox.ALIAS_BRIDGE_TOKEN)
        secretBox.deleteKey(KeystoreSecretBox.LEGACY_ALIAS_RELAY_TOKEN)
        context.emailSyncDataStore.edit { prefs ->
            prefs.remove(KEY_BRIDGE_TOKEN_SEALED)
            prefs.remove(LEGACY_KEY_RELAY_TOKEN_SEALED)
        }
    }

    internal suspend fun readBridgeToken(): String? {
        val prefs = context.emailSyncDataStore.data.first()
        prefs[KEY_BRIDGE_TOKEN_SEALED]?.let { sealed ->
            secretBox.open(KeystoreSecretBox.ALIAS_BRIDGE_TOKEN, sealed)?.let { return it }
        }
        val legacySealed = prefs[LEGACY_KEY_RELAY_TOKEN_SEALED] ?: return null
        return secretBox.open(KeystoreSecretBox.LEGACY_ALIAS_RELAY_TOKEN, legacySealed)
    }

    suspend fun saveNtfyConfig(topic: String, plainSecret: String?) {
        val sealed = plainSecret?.takeIf { it.isNotBlank() }?.let {
            secretBox.seal(KeystoreSecretBox.ALIAS_NTFY_SECRET, it.trim())
        }
        context.emailSyncDataStore.edit { prefs ->
            prefs[KEY_NTFY_TOPIC] = topic.trim()
            if (sealed != null) {
                prefs[KEY_NTFY_SECRET_SEALED] = sealed
            }
        }
    }

    suspend fun clearNtfySecret() {
        secretBox.deleteKey(KeystoreSecretBox.ALIAS_NTFY_SECRET)
        context.emailSyncDataStore.edit { it.remove(KEY_NTFY_SECRET_SEALED) }
    }

    internal suspend fun readNtfySecret(): String? {
        val sealed = context.emailSyncDataStore.data.first()[KEY_NTFY_SECRET_SEALED] ?: return null
        return secretBox.open(KeystoreSecretBox.ALIAS_NTFY_SECRET, sealed)
    }

    suspend fun getGmailHistoryId(): String? = context.emailSyncDataStore.data.first()[KEY_GMAIL_HISTORY_ID]
    suspend fun setGmailHistoryId(historyId: String?) {
        context.emailSyncDataStore.edit { prefs ->
            if (historyId.isNullOrBlank()) prefs.remove(KEY_GMAIL_HISTORY_ID)
            else prefs[KEY_GMAIL_HISTORY_ID] = historyId
        }
    }

    suspend fun getImapCursor(): Pair<Long?, Long?> {
        val prefs = context.emailSyncDataStore.data.first()
        return prefs[KEY_IMAP_UID_VALIDITY] to prefs[KEY_IMAP_LAST_UID]
    }

    suspend fun setImapCursor(uidValidity: Long?, lastUid: Long?) {
        context.emailSyncDataStore.edit { prefs ->
            if (uidValidity == null) prefs.remove(KEY_IMAP_UID_VALIDITY)
            else prefs[KEY_IMAP_UID_VALIDITY] = uidValidity
            if (lastUid == null) prefs.remove(KEY_IMAP_LAST_UID)
            else prefs[KEY_IMAP_LAST_UID] = lastUid
        }
    }

    suspend fun getBridgeCursor(): String? {
        val prefs = context.emailSyncDataStore.data.first()
        return prefs[KEY_BRIDGE_CURSOR] ?: prefs[LEGACY_KEY_RELAY_CURSOR]
    }

    suspend fun setBridgeCursor(cursor: String?) {
        context.emailSyncDataStore.edit { prefs ->
            prefs.remove(LEGACY_KEY_RELAY_CURSOR)
            if (cursor.isNullOrBlank()) prefs.remove(KEY_BRIDGE_CURSOR)
            else prefs[KEY_BRIDGE_CURSOR] = cursor
        }
    }

    suspend fun getRecentFetchedIds(): Set<String> {
        val raw = context.emailSyncDataStore.data.first()[KEY_RECENT_FETCHED_IDS_JSON] ?: return emptySet()
        return runCatching { json.decodeFromString<List<String>>(raw).toSet() }.getOrDefault(emptySet())
    }

    suspend fun recordSyncOutcome(
        syncedAtMillis: Long,
        error: String?,
        newPreviews: List<EmailPreview>,
        newIds: List<String>
    ) {
        context.emailSyncDataStore.edit { prefs ->
            prefs[KEY_LAST_SYNC_AT] = syncedAtMillis
            if (error == null) {
                prefs.remove(KEY_LAST_SYNC_ERROR)
                prefs[KEY_LAST_FETCHED_COUNT] = newPreviews.size
            } else {
                prefs[KEY_LAST_SYNC_ERROR] = error
            }
            if (newIds.isNotEmpty()) {
                val existingIds = prefs[KEY_RECENT_FETCHED_IDS_JSON]
                    ?.let { runCatching { json.decodeFromString<List<String>>(it) }.getOrNull() }
                    .orEmpty()
                val mergedIds = (existingIds + newIds).distinct().takeLast(MAX_RECENT_IDS)
                prefs[KEY_RECENT_FETCHED_IDS_JSON] = json.encodeToString(mergedIds)
            }
            if (newPreviews.isNotEmpty()) {
                val existingPreviews = decodePreviews(prefs[KEY_RECENT_PREVIEWS_JSON])
                val mergedPreviews = (newPreviews + existingPreviews)
                    .distinctBy { it.externalId }
                    .take(MAX_RECENT_PREVIEWS)
                prefs[KEY_RECENT_PREVIEWS_JSON] = json.encodeToString(mergedPreviews)
            }
        }
    }

    suspend fun saveEmailScanRecord(record: SmsScanRecord) {
        context.emailSyncDataStore.edit { prefs ->
            val current = SmsScanRecord.fromJson(prefs[KEY_EMAIL_SCAN_RECORD_JSON])
            if (record.mayReplace(current)) {
                prefs[KEY_EMAIL_SCAN_RECORD_JSON] = record.toJson()
            }
        }
    }

    suspend fun updateLastLiveEmailAt(timestampMillis: Long) {
        context.emailSyncDataStore.edit { prefs ->
            val existing = prefs[KEY_LAST_LIVE_EMAIL_AT]
            if (existing == null || timestampMillis > existing) {
                prefs[KEY_LAST_LIVE_EMAIL_AT] = timestampMillis
            }
        }
    }

    suspend fun getLastEmailScanRecord(): SmsScanRecord? = lastEmailScanRecordFlow.first()

    suspend fun clearSyncHistory() {
        context.emailSyncDataStore.edit { prefs ->
            prefs.remove(KEY_GMAIL_HISTORY_ID)
            prefs.remove(KEY_IMAP_UID_VALIDITY)
            prefs.remove(KEY_IMAP_LAST_UID)
            prefs.remove(KEY_BRIDGE_CURSOR)
            prefs.remove(LEGACY_KEY_RELAY_CURSOR)
            prefs.remove(KEY_LAST_SYNC_AT)
            prefs.remove(KEY_LAST_SYNC_ERROR)
            prefs.remove(KEY_LAST_FETCHED_COUNT)
            prefs.remove(KEY_RECENT_FETCHED_IDS_JSON)
            prefs.remove(KEY_RECENT_PREVIEWS_JSON)
            prefs.remove(KEY_EMAIL_SCAN_RECORD_JSON)
            prefs.remove(KEY_LAST_LIVE_EMAIL_AT)
        }
    }

    suspend fun clearAll() {
        clearImapCredentials()
        clearBridgeToken()
        clearNtfySecret()
        clearSyncHistory()
        context.emailSyncDataStore.edit { it.clear() }
    }

    private fun decodePreviews(raw: String?): List<EmailPreview> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<EmailPreview>>(raw) }.getOrDefault(emptyList())
    }

    companion object {
        const val DEFAULT_POLLING_MINUTES = 30
        private const val MAX_RECENT_IDS = 500
        private const val MAX_RECENT_PREVIEWS = 15

        private val KEY_CONNECTION_MODE = stringPreferencesKey("connection_mode")
        private val KEY_SYNC_STRATEGY = stringPreferencesKey("sync_strategy")
        private val KEY_POLLING_INTERVAL_MIN = intPreferencesKey("polling_interval_minutes")
        private val KEY_SYNC_ON_APP_OPEN = booleanPreferencesKey("sync_on_app_open")
        private val KEY_EMAIL_TRACKING_ENABLED = booleanPreferencesKey("email_tracking_enabled")

        private val KEY_IMAP_EMAIL = stringPreferencesKey("imap_email")
        private val KEY_IMAP_HOST = stringPreferencesKey("imap_host")
        private val KEY_IMAP_PORT = intPreferencesKey("imap_port")
        private val KEY_IMAP_PASSWORD_SEALED = stringPreferencesKey("imap_password_sealed")

        private val KEY_BRIDGE_BASE_URL = stringPreferencesKey("email_bridge_base_url")
        private val KEY_BRIDGE_TOKEN_SEALED = stringPreferencesKey("email_bridge_token_sealed")
        private val KEY_BRIDGE_CURSOR = stringPreferencesKey("email_bridge_cursor")

        // Legacy preference keys migrated transparently on read/write.
        private const val LEGACY_STRATEGY_RELAY_URL = "RELAY_URL"
        private val LEGACY_KEY_RELAY_BASE_URL = stringPreferencesKey("relay_base_url")
        private val LEGACY_KEY_RELAY_TOKEN_SEALED = stringPreferencesKey("relay_token_sealed")
        private val LEGACY_KEY_RELAY_CURSOR = stringPreferencesKey("relay_cursor")

        private val KEY_NTFY_TOPIC = stringPreferencesKey("ntfy_topic")
        private val KEY_NTFY_SECRET_SEALED = stringPreferencesKey("ntfy_secret_sealed")

        private val KEY_GMAIL_HISTORY_ID = stringPreferencesKey("gmail_history_id")
        private val KEY_IMAP_UID_VALIDITY = longPreferencesKey("imap_uid_validity")
        private val KEY_IMAP_LAST_UID = longPreferencesKey("imap_last_uid")

        private val KEY_LAST_SYNC_AT = longPreferencesKey("last_sync_at")
        private val KEY_LAST_SYNC_ERROR = stringPreferencesKey("last_sync_error")
        private val KEY_LAST_FETCHED_COUNT = intPreferencesKey("last_fetched_count")
        private val KEY_RECENT_FETCHED_IDS_JSON = stringPreferencesKey("recent_fetched_ids_json")
        private val KEY_RECENT_PREVIEWS_JSON = stringPreferencesKey("recent_previews_json")

        private val KEY_EMAIL_SCAN_MONTHS = intPreferencesKey("email_scan_months")
        private val KEY_EMAIL_SCAN_ALL_TIME = booleanPreferencesKey("email_scan_all_time")
        private val KEY_EMAIL_SCAN_USE_CUSTOM_DATE = booleanPreferencesKey("email_scan_use_custom_date")
        private val KEY_EMAIL_SCAN_CUSTOM_DATE = longPreferencesKey("email_scan_custom_date")
        private val KEY_EMAIL_SCAN_RECORD_JSON = stringPreferencesKey("email_scan_record_json")
        private val KEY_LAST_LIVE_EMAIL_AT = longPreferencesKey("last_live_email_at")
    }
}
