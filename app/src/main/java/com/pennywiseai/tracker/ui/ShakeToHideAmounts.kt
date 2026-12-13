package com.pennywiseai.tracker.ui

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.utils.AntiTheftSensitivity
import com.pennywiseai.tracker.utils.MotionTrigger
import com.pennywiseai.tracker.utils.ShakeDetector
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Owns the detector and the toggle so both outlive a rotation: the cooldown
 * carries over (shaking through a rotation can't undo the hide), and an accepted
 * motion trigger's save isn't cancelled with the old composition.
 */
@HiltViewModel
class ShakeToHideViewModel @Inject constructor(
    private val preferences: UserPreferencesRepository
) : ViewModel() {
    val enabled: StateFlow<Boolean> = preferences.shakeToHideAmounts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val sensitivity: StateFlow<AntiTheftSensitivity> = preferences.antiTheftSensitivity
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AntiTheftSensitivity.SENSITIVE)

    /** What the screen should say about a motion lock: the new state, and trigger type. */
    data class Toggled(
        val hidden: Boolean,
        val firstShake: Boolean,
        val trigger: MotionTrigger = MotionTrigger.SHAKE
    )

    private val toggled = Channel<Toggled>(Channel.BUFFERED)
    val shakes: Flow<Toggled> = toggled.receiveAsFlow()

    private val detector = ShakeDetector(sensitivity = AntiTheftSensitivity.SENSITIVE)

    init {
        viewModelScope.launch {
            sensitivity.collect { newSensitivity ->
                detector.sensitivity = newSensitivity
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch { preferences.setShakeToHideAmounts(enabled) }
    }

    fun setSensitivity(sensitivity: AntiTheftSensitivity) {
        viewModelScope.launch { preferences.setAntiTheftSensitivity(sensitivity) }
    }

    fun onSample(x: Float, y: Float, z: Float, timestampNs: Long) {
        val trigger = detector.detect(x, y, z, timestampNs) ?: return
        viewModelScope.launch {
            // Lock income and investments immediately, along with data & backup
            com.pennywiseai.tracker.utils.AmountPrivacy.lockAll()
            toggled.send(Toggled(hidden = true, firstShake = preferences.claimShakeToHideHint(), trigger = trigger))
        }
    }
}

/**
 * Anti-Theft & Shake Lock: listens for sudden snatch pulls or phone shakes
 * to lock income and investment amounts app-wide.
 * Listens only while the app is on screen ([LifecycleResumeEffect]) and
 * [active] (unlocked).
 */
@Composable
fun ShakeToHideAmounts(active: Boolean, viewModel: ShakeToHideViewModel) {
    val context = LocalContext.current
    val vibrator = remember(context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.shakes.collect { (_, _, trigger) ->
            // A sharp buzz confirms the lock: a 2-pulse burst for anti-theft / shake
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(
                    VibrationEffect.createWaveform(longArrayOf(0, 60, 50, 90), -1)
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(120)
            }
            val messageRes = if (trigger == MotionTrigger.THEFT_SNATCH) {
                R.string.anti_theft_snatch_locked
            } else {
                R.string.anti_theft_shake_locked
            }
            Toast.makeText(context, messageRes, Toast.LENGTH_SHORT).show()
        }
    }

    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    if (!enabled || !active) return
    LifecycleResumeEffect(viewModel) {
        val sensorManager = context.getSystemService(SensorManager::class.java)
        val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val (x, y, z) = event.values
                viewModel.onSample(x, y, z, event.timestamp)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (accelerometer != null) {
            sensorManager.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_GAME)
        }
        onPauseOrDispose { sensorManager?.unregisterListener(listener) }
    }
}
