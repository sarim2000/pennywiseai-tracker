package com.pennywiseai.tracker.aiaccess

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/** How connected AI apps are allowed to modify PennyWise data. */
enum class AiWriteMode {
    /** Read tools only; write tools and proposals are rejected. */
    READ_ONLY,

    /** Default: relay advertises `propose_*` tools and changes wait for on-phone Approve/Reject. */
    REVIEW_PROPOSALS,

    /** Legacy / automated mode: relay calls write tools directly on-device (respecting fork guards). */
    DIRECT_AUTO_APPLY
}

/**
 * Controls whether and how connected AI apps may modify data.
 * Defaults to [AiWriteMode.REVIEW_PROPOSALS] so changes stage for explicit user approval.
 */
@Singleton
class AiWriteAccess @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("ai_access", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _mode = MutableStateFlow(loadMode())
    val mode: StateFlow<AiWriteMode> = _mode.asStateFlow()

    /** True only when [AiWriteMode.DIRECT_AUTO_APPLY] is active. */
    val allowed: StateFlow<Boolean> = _mode
        .map { it == AiWriteMode.DIRECT_AUTO_APPLY }
        .stateIn(scope, SharingStarted.Eagerly, _mode.value == AiWriteMode.DIRECT_AUTO_APPLY)

    private fun loadMode(): AiWriteMode {
        val raw = prefs.getString(KEY_MODE, null)
        if (raw != null) {
            return try {
                AiWriteMode.valueOf(raw)
            } catch (_: Exception) {
                AiWriteMode.REVIEW_PROPOSALS
            }
        }
        return if (prefs.getBoolean(KEY_LEGACY_ALLOW_CHANGES, false)) {
            AiWriteMode.DIRECT_AUTO_APPLY
        } else {
            AiWriteMode.REVIEW_PROPOSALS
        }
    }

    fun setMode(mode: AiWriteMode) {
        prefs.edit {
            putString(KEY_MODE, mode.name)
            putBoolean(KEY_LEGACY_ALLOW_CHANGES, mode == AiWriteMode.DIRECT_AUTO_APPLY)
        }
        _mode.value = mode
    }

    /** Convenience helper preserved for direct auto-apply toggle callers/tests. */
    fun set(allowed: Boolean) {
        setMode(if (allowed) AiWriteMode.DIRECT_AUTO_APPLY else AiWriteMode.REVIEW_PROPOSALS)
    }

    private companion object {
        const val KEY_MODE = "write_mode"
        const val KEY_LEGACY_ALLOW_CHANGES = "allow_changes"
    }
}
