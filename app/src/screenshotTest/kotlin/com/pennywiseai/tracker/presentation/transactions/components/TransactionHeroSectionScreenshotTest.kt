package com.pennywiseai.tracker.presentation.transactions.components

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.pennywiseai.tracker.data.preferences.ThemeStyle

class TransactionHeroSectionScreenshotTest {

    @PreviewTest
    @Preview(name = "White Theme", widthDp = 412, showBackground = true)
    @Composable
    fun TransactionHeroWithDuplicatesWhite() {
        TransactionHeroSectionPreviewContent(
            isDark = false,
            duplicateCount = 2,
            themeStyle = ThemeStyle.DYNAMIC
        )
    }

    @PreviewTest
    @Preview(name = "Branded Light Theme", widthDp = 412, showBackground = true)
    @Composable
    fun TransactionHeroWithDuplicatesLight() {
        TransactionHeroSectionPreviewContent(
            isDark = false,
            duplicateCount = 2,
            themeStyle = ThemeStyle.BRANDED
        )
    }

    @PreviewTest
    @Preview(
        name = "Dark AMOLED Theme",
        widthDp = 412,
        uiMode = Configuration.UI_MODE_NIGHT_YES,
        showBackground = true
    )
    @Composable
    fun TransactionHeroWithDuplicatesDarkAmoled() {
        TransactionHeroSectionPreviewContent(
            isDark = true,
            isAmoled = true,
            duplicateCount = 1,
            themeStyle = ThemeStyle.DYNAMIC
        )
    }
}
