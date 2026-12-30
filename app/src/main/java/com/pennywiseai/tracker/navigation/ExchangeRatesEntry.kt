package com.pennywiseai.tracker.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.presentation.exchangerates.ExchangeRatesScreen
import com.pennywiseai.tracker.ui.components.BackButton
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter

/** [ExchangeRatesScreen] (in :feature:exchangerates) with the app's top bar and formatters. */
@Composable
fun ExchangeRatesEntry(onNavigateBack: () -> Unit) {
    ExchangeRatesScreen(
        topBar = { title, scrollBehaviorSmall, scrollBehaviorLarge, hazeState, actions ->
            CustomTitleTopAppBar(
                revealAmountsAction = false, // shows no amounts
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = title,
                hasBackButton = true,
                navigationContent = {
                    BackButton(onNavigateBack)
                },
                actionContent = actions,
                hazeState = hazeState,
            )
        },
        formatDateTime = { it.format(AppDates.dateTimeFormatter()) },
        currencySymbol = CurrencyFormatter::getCurrencySymbol,
        cancelLabel = stringResource(R.string.accounts_action_cancel),
    )
}
