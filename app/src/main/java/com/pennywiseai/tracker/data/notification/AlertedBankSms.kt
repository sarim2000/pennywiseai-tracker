package com.pennywiseai.tracker.data.notification

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Bank SMS that PennyWise has posted its own transaction alert for, so the notification
 * listener can dismiss the SMS app's alert of the same text. In memory only: after the
 * process dies nothing matches, and every SMS alert stays.
 */
object AlertedBankSms {
    internal const val TTL_MS = 10 * 60_000L
    internal const val MAX_ENTRIES = 50

    /** One alerted SMS, and the id of the PennyWise alert that stands in for it. */
    class Entry internal constructor(val body: String, val notificationId: Int, internal val at: Long)

    private val entries = ArrayDeque<Entry>()
    private val _recorded = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Fires after each [record], for an SMS alert that was posted before PennyWise's. */
    val recorded: SharedFlow<Unit> = _recorded.asSharedFlow()

    /** [now] is `SystemClock.elapsedRealtime()`, which a clock change can't move. */
    fun record(body: String, notificationId: Int, now: Long) {
        synchronized(entries) {
            entries.addLast(Entry(normalize(body), notificationId, now))
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
        }
        _recorded.tryEmit(Unit)
    }

    fun isEmpty(now: Long): Boolean = synchronized(entries) {
        prune(now)
        entries.isEmpty()
    }

    /**
     * The entries an SMS app's alert showing [messages] stands for, one per message, or null
     * when any message isn't one PennyWise alerted on (an OTP from the same sender, a second
     * SMS with the same text, one it couldn't read): then the whole alert stays.
     */
    fun match(messages: List<CharSequence?>, now: Long): List<Entry>? = synchronized(entries) {
        prune(now)
        matchIn(entries, messages)
    }

    /** Spends [used], so the same entries can't stand for a later SMS too. */
    fun consume(used: List<Entry>) = synchronized(entries) {
        used.forEach { entry -> entries.removeAll { it === entry } }
    }

    fun clear() = synchronized(entries) { entries.clear() }

    internal fun matchIn(available: List<Entry>, messages: List<CharSequence?>): List<Entry>? {
        if (messages.isEmpty()) return null
        val left = available.toMutableList()
        return messages.map { text ->
            val body = text?.let { normalize(it.toString()) } ?: return null
            left.firstOrNull { it.body == body }?.also { left.remove(it) } ?: return null
        }
    }

    private fun prune(now: Long) {
        entries.removeAll { now - it.at > TTL_MS || now < it.at }
    }

    internal fun normalize(body: String): String = body.replace("\r\n", "\n").trim()
}
