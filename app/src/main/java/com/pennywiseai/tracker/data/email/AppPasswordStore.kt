package com.pennywiseai.tracker.data.email

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.tracker.core.DeviceSecretBox
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

// Its own file, left out of phone-to-phone transfer in data_extraction_rules.xml: the key stays on this phone.
private val Context.appPasswordStore by preferencesDataStore(
    name = "gmail_app_password",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** The Gmail app password, sealed with a Keystore key of its own. Never logged, backed up or sent anywhere but Gmail. */
@Singleton
class AppPasswordStore @Inject constructor(@ApplicationContext private val context: Context) {
    class Login(val address: String, val password: String)

    private val addressKey = stringPreferencesKey("address")
    private val sealedKey = stringPreferencesKey("sealed")

    /** Null when none is saved, or its key is gone. */
    suspend fun load(): Login? {
        val saved = context.appPasswordStore.data.first()
        val sealed = saved[sealedKey] ?: return null
        val password = runCatching { DeviceSecretBox.open(sealed, ALIAS) }.getOrNull() ?: return null
        return Login(saved[addressKey] ?: return null, password)
    }

    suspend fun save(login: Login) {
        val sealed = DeviceSecretBox.seal(login.password, ALIAS)
        context.appPasswordStore.edit {
            it[addressKey] = login.address
            it[sealedKey] = sealed
        }
    }

    suspend fun clear() {
        context.appPasswordStore.edit { it.clear() }
        runCatching { DeviceSecretBox.delete(ALIAS) }
    }

    private companion object {
        const val ALIAS = "pennywise_gmail_app_password"
    }
}
