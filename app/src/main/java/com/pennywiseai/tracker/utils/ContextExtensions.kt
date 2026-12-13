package com.pennywiseai.tracker.utils

import android.content.Context
import android.content.ContextWrapper
import androidx.fragment.app.FragmentActivity

/**
 * Traverses ContextWrapper chains to locate the underlying FragmentActivity.
 * Essential inside Compose ModalBottomSheet, Dialog, and Popup composables
 * where LocalContext.current is a ContextThemeWrapper rather than FragmentActivity directly.
 */
tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}
