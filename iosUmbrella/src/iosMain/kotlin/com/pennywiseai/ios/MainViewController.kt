package com.pennywiseai.ios

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/**
 * The whole shared UI in one view controller. The Swift shell hosts it
 * full-screen and overlays the native tab bar, driven by [chrome]. Named like
 * a type, as Compose Multiplatform's own iOS entry points are.
 */
@Suppress("ktlint:standard:function-naming")
fun MainViewController(chrome: NavChromeBridge): UIViewController = ComposeUIViewController {
    // The UI joins in the next change; chrome keeps its defaults until then.
    chrome.state
}
