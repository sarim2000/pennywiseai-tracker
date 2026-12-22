package com.pennywiseai.tracker.data.preferences

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per taught sender: how many of its messages the user has confirmed, whether the offer to add
 * them automatically was answered, and since when automatic adding has been on (opt-in:
 * nothing is added on its own until the user switches it on for that sender).
 *
 * Kept apart from [LearnedSendersStore] (which reads its whole file as sender-to-account) and
 * not part of backups: a restored phone starts with every sender off, and the user decides again.
 * Keyed by the sender key a template stores ([LearnedSendersStore.normalize] applied once, by the
 * caller: normalizing a key again isn't always a no-op). One JSON map in preferences, like [TaughtTemplatesStore]; no table, no migration.
 */
@Singleton
class TaughtSenderAutoAddStore @Inject constructor(
    @ApplicationContext context: Context
) {
    @Serializable
    data class State(
        val confirmed: Int = 0,
        val offerAnswered: Boolean = false,
        /** Wall-clock millis the switch was turned on; 0 = off. Only messages from after it are added. */
        val onSince: Long = 0L
    ) {
        val isOn: Boolean get() = onSince > 0L

        /** Three confirmations earn one offer; answering it, or switching on by hand, ends it. */
        val offerPending: Boolean get() = confirmed >= OFFER_AT && !offerAnswered && !isOn
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun all(): Map<String, State> {
        val raw = prefs.getString(KEY, null) ?: return emptyMap()
        return try {
            JSON.decodeFromString(SERIALIZER, raw)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Couldn't read auto-add state", e)
            emptyMap()
        }
    }

    val allFlow: Flow<Map<String, State>> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(all()) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(all())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun state(senderKey: String): State = all()[senderKey] ?: State()

    /** Millis since which messages from [senderKey] are added automatically, or null while it's off. */
    fun onSince(senderKey: String): Long? = state(senderKey).onSince.takeIf { it > 0L }

    /** The user confirmed one more message that a taught template read. */
    fun recordConfirmation(senderKey: String) = update(senderKey) { it.copy(confirmed = it.confirmed + 1) }

    /** Turning it on also answers the offer, so turning it off later doesn't bring the offer back. */
    fun turnOn(senderKey: String, now: Long = System.currentTimeMillis()) =
        update(senderKey) { it.copy(onSince = now.coerceAtLeast(1L), offerAnswered = true) }

    fun turnOff(senderKey: String) = update(senderKey) { it.copy(onSince = 0L) }

    /** "Not now": never offered again for this sender; the switch stays available. */
    fun dismissOffer(senderKey: String) = update(senderKey) { it.copy(offerAnswered = true) }

    private fun update(key: String, change: (State) -> State) {
        synchronized(LOCK) {
            if (key.isBlank()) return
            val map = all()
            val next = map + (key to change(map[key] ?: State()))
            prefs.edit().putString(KEY, JSON.encodeToString(SERIALIZER, next)).apply()
        }
    }

    companion object {
        private const val TAG = "TaughtSenderAutoAdd"
        private const val PREFS_NAME = "taught_sender_auto_add"
        private const val KEY = "senders"
        const val OFFER_AT = 3

        private val LOCK = Any()
        private val SERIALIZER = MapSerializer(String.serializer(), State.serializer())
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
