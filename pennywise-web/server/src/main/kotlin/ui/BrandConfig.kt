package com.example.ui

/**
 * Centralized brand and upstream-attribution strings for the web server.
 * Override via environment variables (BRAND_NAME, SITE_ORIGIN, REPO_URL, PLAY_STORE_URL)
 * to rename or re-point without code edits.
 */
object BrandConfig {
    val APP_NAME: String = System.getenv("BRAND_NAME")?.takeIf { it.isNotBlank() } ?: "Autocent"
    val APP_DISPLAY_NAME: String = "$APP_NAME"
    val SITE_ORIGIN: String = (System.getenv("SITE_ORIGIN")?.takeIf { it.isNotBlank() } ?: "https://autocent.paresh.is-cool.dev").trimEnd('/')
    val REPO_URL: String = (System.getenv("REPO_URL")?.takeIf { it.isNotBlank() } ?: "https://github.com/paresh996/autocent").trimEnd('/')
    val ISSUES_URL: String = "$REPO_URL/issues"
    val PRIVACY_URL: String = "$REPO_URL/blob/main/PRIVACY.md"
    val LICENSE_URL: String = "$REPO_URL/blob/main/LICENSE"
    val PLAY_STORE_URL: String = System.getenv("PLAY_STORE_URL")?.takeIf { it.isNotBlank() }
        ?: "https://play.google.com/store/apps/details?id=com.pennywiseai.tracker"

    const val UPSTREAM_NAME: String = "PennyWise"
    const val UPSTREAM_URL: String = "https://pennywise.zynth.dev"
    const val UPSTREAM_REPO_URL: String = "https://github.com/sarim2000/pennywiseai-tracker"
    const val UPSTREAM_ISSUES_URL: String = "$UPSTREAM_REPO_URL/issues"
    val ATTRIBUTION_NOTE: String = "$APP_NAME cannot be possible without its base, $UPSTREAM_NAME."
    const val ATTRIBUTION_CTA: String = "Visit PennyWise"
}
