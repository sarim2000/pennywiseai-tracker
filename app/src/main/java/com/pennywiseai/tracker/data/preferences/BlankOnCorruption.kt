package com.pennywiseai.tracker.data.preferences

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences

/**
 * For a store whose contents are rebuilt or have fine defaults: a file that can't be parsed
 * starts over empty. Without a handler every read throws until the user clears the app's data.
 */
internal val blankOnCorruption = ReplaceFileCorruptionHandler<Preferences> { emptyPreferences() }
