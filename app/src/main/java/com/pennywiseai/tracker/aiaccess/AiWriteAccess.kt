package com.pennywiseai.tracker.aiaccess

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the user lets connected AI apps do beyond reading: change data, and see notes. Both are
 * off by default: apps paired before either existed were connected on a promise of neither.
 */
@Singleton
class AiWriteAccess @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("ai_access", Context.MODE_PRIVATE)
    private val _allowed = MutableStateFlow(prefs.getBoolean(KEY, false))
    val allowed: StateFlow<Boolean> = _allowed.asStateFlow()

    fun set(allowed: Boolean) {
        prefs.edit { putBoolean(KEY, allowed) }
        _allowed.value = allowed
    }

    private val _notes = MutableStateFlow(prefs.getBoolean(KEY_NOTES, false))
    /** Whether transactions reach AI apps with the user's notes. */
    val notes: StateFlow<Boolean> = _notes.asStateFlow()

    fun setNotes(shared: Boolean) {
        prefs.edit { putBoolean(KEY_NOTES, shared) }
        _notes.value = shared
    }

    private companion object {
        const val KEY = "allow_changes"
        const val KEY_NOTES = "share_notes"
    }
}
