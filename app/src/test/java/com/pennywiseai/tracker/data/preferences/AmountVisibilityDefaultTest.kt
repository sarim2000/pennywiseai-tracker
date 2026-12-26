package com.pennywiseai.tracker.data.preferences

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.pennywiseai.tracker.core.AppForegroundState
import com.pennywiseai.tracker.data.events.MascotMoment
import com.pennywiseai.tracker.data.events.MascotMoments
import com.pennywiseai.tracker.ui.components.setAmountsHidden
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.CurrencyFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * #1077 review: until the user taps the eye, only Home hides amounts. Masking every
 * screen by default made a fresh import look empty.
 */
class AmountVisibilityDefaultTest {

    private class FakeContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File =
            File(System.getProperty("java.io.tmpdir"), "pennywise_amount_visibility_" + System.nanoTime()).apply { mkdirs() }
    }

    @Test
    fun `with no saved choice Home hides amounts but other screens show them`() = runBlocking {
        val repository = UserPreferencesRepository(FakeContext()) {}

        assertTrue(repository.isBalanceHidden.first())
        assertFalse(repository.isAmountHiddenEverywhere.first())
    }

    @Test
    fun `with no saved choice all of Home masks while it shows, and leaving Home shows amounts again`() {
        val amount = java.math.BigDecimal("1234.50")
        try {
            AmountPrivacy.hidden = false // the mirror of isAmountHiddenEverywhere with no saved choice
            AmountPrivacy.homeHidden = true // Home on screen, its eye closed (isBalanceHidden)
            assertEquals(AmountPrivacy.MASK, CurrencyFormatter.formatCurrency(amount, "USD"))

            AmountPrivacy.homeHidden = false // Home left the screen
            assertTrue(CurrencyFormatter.formatCurrency(amount, "USD") != AmountPrivacy.MASK)
        } finally {
            AmountPrivacy.homeHidden = false
            AmountPrivacy.hidden = false
        }
    }

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `the top bars eye shows them everywhere, a double tap keeps them shown, and the owl hears it once`() = runBlocking {
        // Its own file: the Context constructor shares one DataStore across the test JVM.
        val scope = CoroutineScope(Dispatchers.IO + Job())
        val store = PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "user_preferences.preferences_pb") }
        val repository = UserPreferencesRepository(store) {}
        repository.toggleBalanceHidden(hiddenWhenUnset = false) // a shake hides them everywhere
        assertTrue(repository.isAmountHiddenEverywhere.first())

        val moments = MascotMoments(AppForegroundState { true })
        val heard = mutableListOf<MascotMoment>()
        val listening = launch(Dispatchers.Unconfined) { moments.moments.collect { heard += it } }

        // A double tap before the eye redraws: both taps saw "hidden", so both show.
        setAmountsHidden(repository, moments, hidden = false)
        setAmountsHidden(repository, moments, hidden = false)

        assertFalse(repository.isAmountHiddenEverywhere.first())
        assertFalse(repository.isBalanceHidden.first())
        // Like Home's eye and a shake: the Chat tab's owl uncovers its eyes, once.
        assertEquals(listOf(MascotMoment.AmountsShown), heard)
        listening.cancel()
        scope.cancel()
    }
}
