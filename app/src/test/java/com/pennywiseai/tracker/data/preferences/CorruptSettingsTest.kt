package com.pennywiseai.tracker.data.preferences

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.pennywiseai.tracker.presentation.onboarding.OnBoardingStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CorruptSettingsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private val lock = booleanPreferencesKey("app_lock_enabled")

    @After fun tearDown() = scope.cancel()

    private fun corruptStore(handler: ReplaceFileCorruptionHandler<Preferences>) = PreferenceDataStoreFactory.create(
        corruptionHandler = handler,
        scope = scope,
        produceFile = { File(tmp.root, "corrupt.preferences_pb").apply { writeBytes(byteArrayOf(0x0A, 0x7F)) } },
    )

    @Test
    fun `unreadable settings start over at setup with app lock on, and it can be turned off`() = runBlocking {
        val store = corruptStore(userPreferencesCorruptionHandler)
        assertEquals(preferencesOf(lock to true, stringPreferencesKey("onboarding_step") to OnBoardingStep.WELCOME.name), store.data.first())
        store.edit { it[lock] = false }
        assertEquals(false, store.data.first()[lock])
    }

    @Test
    fun `an unreadable widget store starts over empty`() = runBlocking {
        assertEquals(emptyPreferences(), corruptStore(blankOnCorruption).data.first())
    }
}
