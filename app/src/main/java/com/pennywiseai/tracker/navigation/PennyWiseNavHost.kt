package com.pennywiseai.tracker.navigation

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.layout
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.SavedStateViewModelFactory
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import androidx.savedstate.serialization.encodeToSavedState
import com.pennywiseai.tracker.data.contacts.LocalMerchantDisplay
import com.pennywiseai.tracker.data.contacts.displayMerchantName
import com.pennywiseai.tracker.domain.insights.InsightAction
import com.pennywiseai.tracker.ui.LocalNavAnimatedVisibilityScope
import com.pennywiseai.tracker.ui.LocalSharedTransitionScope
import com.pennywiseai.tracker.ui.animations.LocalNavEntrance
import com.pennywiseai.tracker.ui.animations.pwPop
import com.pennywiseai.tracker.ui.animations.pwPredictivePop
import com.pennywiseai.tracker.ui.animations.pwPush
import com.pennywiseai.tracker.ui.components.LocalProfiles
import com.pennywiseai.tracker.ui.viewmodel.MainViewModel
import kotlinx.serialization.serializer

/** navigate(key) { launchSingleTop = true }: the same kind of screen on top is replaced, not stacked. */
fun NavBackStack<NavKey>.navigate(key: NavKey) {
    val top = lastOrNull()
    when {
        top == key -> Unit
        top != null && top::class == key::class -> set(lastIndex, key)
        else -> add(key)
    }
}

/**
 * Back from the screen [key]: pops only while it's still on top, so a double tap
 * on a back arrow can't pop the screen under it too (was safePopBackStack).
 */
fun NavBackStack<NavKey>.pop(key: NavKey) {
    if (size > 1 && lastOrNull() == key) removeAt(lastIndex)
}

/**
 * System back. A second press can land before the first one's screen change is drawn, while back is
 * still taken by us; NavDisplay's own default would then remove the last screen, and it crashes on
 * an empty stack.
 */
fun NavBackStack<NavKey>.back() {
    if (size > 1) removeAt(lastIndex)
}

/**
 * Opens [key] from the screen [from]: back to it when it's the entry right under [from], so a
 * link from a row a list showed doesn't stack that list again; otherwise on top of [from]. Only the
 * direct parent counts, so no other screen deeper in the stack is ever dropped.
 */
fun NavBackStack<NavKey>.openFrom(from: NavKey, key: NavKey) {
    val under = getOrNull(lastIndex - 1)
    when {
        lastOrNull() != from -> navigate(key)
        under != null && sameScreen(under, key) -> removeAt(lastIndex)
        // Stacks even when [key] is the same kind of screen (a payment's detail over its
        // expense's), where [navigate] would replace [from] and back would skip it.
        else -> add(key)
    }
}

/**
 * Whether [a] and [b] open the same screen. A related list's row profile doesn't count: the
 * list under a detail already shows that row, whichever row's link opened the list.
 */
private fun sameScreen(a: NavKey, b: NavKey) = a == b ||
    (a is TransactionsWithFilter && b is TransactionsWithFilter && a.copy(rowProfileId = null) == b.copy(rowProfileId = null))

/** popUpTo(the last screen matching [match]) { inclusive = true }, then [key] in its place. */
fun NavBackStack<NavKey>.replaceLast(key: NavKey, match: (NavKey) -> Boolean) {
    val i = indexOfLast(match)
    if (i < 0) return navigate(key)
    subList(i + 1, size).clear()
    set(i, key)
}

/**
 * Per-entry saveable state and ViewModelStore, so ViewModels stay scoped to their entry,
 * and [LocalNavEntrance] for whether the entry came in on a transition.
 */
@Composable
fun rememberEntryDecorators(): List<NavEntryDecorator<NavKey>> = listOf(
    rememberSaveableStateHolderNavEntryDecorator(),
    rememberViewModelStoreNavEntryDecorator(),
    navEntranceDecorator
)

// An entry's first frame is mid-transition (PreEnter) unless it's the host's first screen.
// A nested host's first screen inherits its parent's answer: Home arriving inside MainScreen
// on the root host's transition (onboarding → Home) is still entering on that transition.
private val navEntranceDecorator = NavEntryDecorator<NavKey> { entry ->
    val transition = LocalNavAnimatedContentScope.current.transition
    val inherited = LocalNavEntrance.current
    val entering = remember { inherited || transition.currentState != transition.targetState }
    CompositionLocalProvider(LocalNavEntrance provides entering) { entry.Content() }
}

/**
 * A closed screen stays above the one it uncovers until every animation has settled, long after it
 * has faded out, and took the taps meant for that screen. [isOpen] tells it from the screen under a
 * back swipe, which leaves too but keeps its touches: a cancelled swipe brings it back.
 */
fun ((NavKey) -> NavEntry<NavKey>).letTouchesThroughOnceClosed(isOpen: (NavKey) -> Boolean): (NavKey) -> NavEntry<NavKey> = { key ->
    val entry = this(key)
    NavEntry(navEntry = entry) { k: NavKey ->
        val leaving = LocalNavAnimatedContentScope.current.transition.targetState == EnterExitState.PostExit
        Box(Modifier.letTouchesThrough(leaving && !isOpen(k)), propagateMinConstraints = true) { entry.Content() }
    }
}

/**
 * While [enabled], touches go to whatever is behind, and this still draws in place: Compose has no
 * switch for that, so the content is placed out of a finger's reach and drawn shifted back.
 */
private fun Modifier.letTouchesThrough(enabled: Boolean): Modifier {
    val away = if (enabled) OUT_OF_REACH_PX else 0
    return drawWithContent { translate(left = -away.toFloat()) { this@drawWithContent.drawContent() } }
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) { placeable.place(away, 0) }
        }
}

private const val OUT_OF_REACH_PX = 20_000

/**
 * Hands each key's properties to its entry's ViewModels as SavedStateHandle
 * arguments, as navigation-compose did, so `savedStateHandle.get<Long>("goalId")`
 * keeps working. Replaces the inherited default args rather than merging them,
 * or the activity's intent extras would leak into every screen's handle.
 */
fun withRouteArgs(provider: (NavKey) -> NavEntry<NavKey>): (NavKey) -> NavEntry<NavKey> = { key ->
    val entry = provider(key)
    NavEntry(navEntry = entry) { k: NavKey -> RouteArgs(k) { entry.Content() } }
}

@Composable
private fun RouteArgs(key: NavKey, content: @Composable () -> Unit) {
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "No ViewModelStoreOwner" }
    val owner = remember(parent, key) {
        val args = encodeToSavedState(serializer(key.javaClass), key)
        val defaults = parent as? HasDefaultViewModelProviderFactory
        object : ViewModelStoreOwner by parent, HasDefaultViewModelProviderFactory {
            override val defaultViewModelProviderFactory =
                defaults?.defaultViewModelProviderFactory ?: SavedStateViewModelFactory()
            override val defaultViewModelCreationExtras: CreationExtras
                get() = MutableCreationExtras(defaults?.defaultViewModelCreationExtras ?: CreationExtras.Empty)
                    .apply { set(DEFAULT_ARGS_KEY, args) }
        }
    }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner, content = content)
}

/** Home and Transaction detail cross-fade both ways (shared-element transaction rows). */
private fun fadeOnly(m: MotionScheme): Map<String, Any> {
    fun fade() = fadeIn(m.defaultEffectsSpec()) togetherWith fadeOut(m.fastEffectsSpec())
    return NavDisplay.transitionSpec { fade() } +
        NavDisplay.popTransitionSpec { fade() } +
        NavDisplay.predictivePopTransitionSpec { fade() }
}

@Composable
fun PennyWiseNavHost(
    backStack: NavBackStack<NavKey>,
    modifier: Modifier = Modifier,
    onEditComplete: () -> Unit = {},
    widgetTab: NavKey? = null,
    onWidgetTabHandled: () -> Unit = {},
    onHomeOnTopChange: (Boolean) -> Unit = {},
) {
    val motion = MaterialTheme.motionScheme
    val fadeOnly = remember(motion) { fadeOnly(motion) }
    // Alias, then contact name, for a merchant: provided here so screens outside the tabs
    // (a filtered transaction list, #1752) show the same name as the tabs do.
    val mainViewModel: MainViewModel = hiltViewModel()
    val useContactsForVpa by mainViewModel.useContactsForVpa.collectAsStateWithLifecycle()
    val merchantAliases by mainViewModel.merchantAliases.collectAsStateWithLifecycle()
    val profiles by mainViewModel.profiles.collectAsStateWithLifecycle()
    val merchantDisplay = remember(useContactsForVpa, merchantAliases) {
        { raw: String? ->
            displayMerchantName(raw, useContactsForVpa, mainViewModel.contactsResolver, merchantAliases)
        }
    }
    SharedTransitionLayout {
        CompositionLocalProvider(
            LocalSharedTransitionScope provides this@SharedTransitionLayout,
            LocalMerchantDisplay provides merchantDisplay,
            LocalProfiles provides profiles,
        ) {
            NavDisplay(
                backStack = backStack,
                modifier = modifier
                    .background(MaterialTheme.colorScheme.background)
                    .dropSecondTapAfterClose { backStack },
                onBack = { backStack.back() },
                entryDecorators = rememberEntryDecorators(),
                transitionSpec = { pwPush(motion) },
                popTransitionSpec = { pwPop(motion) },
                predictivePopTransitionSpec = { pwPredictivePop() },
                entryProvider = withRouteArgs(entryProvider {
                    // At once: a fade-in shows the screen it's locking through it.
                    entry<AppLock>(metadata = NavDisplay.transitionSpec { EnterTransition.None togetherWith fadeOut(motion.fastEffectsSpec()) }) {
                        com.pennywiseai.tracker.presentation.applock.AppLockScreen(
                            onUnlocked = {
                                // Back to the screen it covered. Pops AppLock itself, so a repeat
                                // call (a second success mid-transition) doesn't pop that screen too.
                                val i = backStack.lastIndexOf(AppLock)
                                if (i > 0) {
                                    backStack.subList(i, backStack.size).clear()
                                } else if (i == 0) {
                                    backStack.replaceLast(Home) { it == AppLock }
                                }
                            }
                        )
                    }
                    entry<OnBoarding> {
                        com.pennywiseai.tracker.presentation.onboarding.OnBoardingScreen(
                            onOnboardingComplete = {
                                backStack.replaceLast(Home) { it == OnBoarding }
                            }
                        )
                    }
                    entry<Home>(metadata = fadeOnly) {
                        CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides LocalNavAnimatedContentScope.current) {
                            MainScreen(
                                rootBackStack = backStack,
                                mainViewModel = mainViewModel,
                                widgetTab = widgetTab,
                                onWidgetTabHandled = onWidgetTabHandled,
                                onHomeOnTopChange = onHomeOnTopChange,
                            )
                        }
                    }

                    entry<BackgroundAccess> { key ->
                        com.pennywiseai.tracker.presentation.settings.BackgroundAccessScreen(
                            onNavigateBack = { backStack.pop(key) }
                        )
                    }

                    entry<SmsCheckup> { key ->
                        com.pennywiseai.tracker.presentation.settings.SmsCheckupScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onOpenBackgroundAccess = { backStack.navigate(BackgroundAccess) },
                            onOpenUnrecognized = { backStack.navigate(UnrecognizedSms) }
                        )
                    }

                    entry<LearnedCategories> { key ->
                        LearnedCategoriesEntry(
                            onNavigateBack = { backStack.pop(key) }
                        )
                    }

                    entry<AiAccess> { key ->
                        com.pennywiseai.tracker.presentation.settings.aiaccess.AiAccessScreen(
                            onNavigateBack = { backStack.pop(key) }
                        )
                    }

                    entry<Webhooks> { key ->
                        com.pennywiseai.tracker.presentation.settings.webhooks.WebhooksScreen(
                            onNavigateBack = { backStack.pop(key) }
                        )
                    }

                    // Settings opens it inside its tab; a taught message's notification opens it here.
                    entry<UnrecognizedSms> { key ->
                        com.pennywiseai.tracker.presentation.unrecognized.UnrecognizedSmsScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onAddSuggestion = { draft -> backStack.navigate(draft) }
                        )
                    }

                    entry<TransactionDetail>(metadata = fadeOnly) { key ->
                        CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides LocalNavAnimatedContentScope.current) {
                            com.pennywiseai.tracker.presentation.transactions.TransactionDetailScreen(
                                transactionId = key.transactionId,
                                onNavigateBack = {
                                    onEditComplete()
                                    backStack.pop(key)
                                },
                                onNavigateToLoanDetail = { loanId ->
                                    backStack.navigate(LoanDetail(loanId))
                                },
                                onDuplicateTransaction = { sourceId ->
                                    backStack.navigate(AddTransaction(sourceTransactionId = sourceId))
                                },
                                onNavigateToGoal = { goalId ->
                                    backStack.navigate(GoalDetail(goalId))
                                },
                                onCreateGoal = {
                                    backStack.navigate(GoalEdit())
                                },
                                // A linked payment or expense stacks on top, so back returns here.
                                onNavigateToTransaction = { id ->
                                    backStack.openFrom(key, TransactionDetail(id))
                                },
                                onNavigateToReimbursements = {
                                    backStack.navigate(Reimbursements)
                                },
                                onOpenRelated = { merchant, category, currency, profileId ->
                                    backStack.openFrom(key, relatedTransactions(merchant, category, currency, profileId))
                                }
                            )
                        }
                    }

                    entry<AddTransaction> { key ->
                        com.pennywiseai.tracker.presentation.add.AddScreen(
                            initialForm = key.form,
                            onNavigateBack = {
                                backStack.pop(key)
                            },
                            onAddAccount = { backStack.navigate(AddAccount) }
                        )
                    }

                    entry<Rules> { key ->
                        com.pennywiseai.tracker.presentation.rules.RulesScreen(
                            onNavigateBack = {
                                backStack.pop(key)
                            },
                            offerApplyRuleId = key.offerApplyRuleId,
                            onNavigateToCreateRule = {
                                backStack.navigate(CreateRule())
                            },
                            onNavigateToEditRule = { ruleId ->
                                backStack.navigate(CreateRule(ruleId = ruleId))
                            },
                            onNavigateToDuplicateRule = { ruleId ->
                                backStack.navigate(CreateRule(duplicateFromId = ruleId))
                            }
                        )
                    }

                    entry<CreateRule> { createRule ->
                        val rulesViewModel: com.pennywiseai.tracker.presentation.rules.RulesViewModel = hiltViewModel()

                        // Collect rules from the flow to find the rule being edited or duplicated.
                        val rules by rulesViewModel.rules.collectAsStateWithLifecycle()
                        val isEditing = createRule.ruleId != null

                        // Stable id for a duplicate, kept across recompositions/config changes.
                        val duplicateId = rememberSaveable { java.util.UUID.randomUUID().toString() }

                        // The rule as first loaded, kept from then on: one changed or deleted elsewhere
                        // must not reset or blank an open form.
                        val sourceId = createRule.ruleId ?: createRule.duplicateFromId
                        var source by remember { mutableStateOf<com.pennywiseai.tracker.domain.model.rule.TransactionRule?>(null) }
                        if (source == null) source = rules.firstOrNull { it.id == sourceId }
                        // Wait for it: a form opened without it would reset, and drop edits restored
                        // after the app was killed, when it arrives.
                        if (sourceId != null && source == null) return@entry

                        // Edit prefills from the saved rule; duplicate prefills from the source but
                        // becomes a fresh rule (new id, "(copy)" name) so saving inserts a new one.
                        val prefillRule = source?.let {
                            if (isEditing) it else it.copy(
                                id = duplicateId,
                                name = androidx.compose.ui.res.stringResource(com.pennywiseai.tracker.R.string.rules_copy_name, it.name),
                                isSystemTemplate = false
                            )
                        }
                        val accounts by rulesViewModel.accounts.collectAsStateWithLifecycle()
                        val categories by rulesViewModel.categories.collectAsStateWithLifecycle()

                        com.pennywiseai.tracker.presentation.rules.CreateRuleScreen(
                            onNavigateBack = {
                                backStack.pop(createRule)
                            },
                            onSaveRule = { rule ->
                                // Edit updates in place; create/duplicate inserts a new rule.
                                if (isEditing) {
                                    rulesViewModel.updateRule(rule)
                                } else {
                                    rulesViewModel.createRule(rule)
                                }
                                backStack.pop(createRule)
                                // A new rule changes nothing already saved: have the list offer to apply it.
                                if (!isEditing && backStack.lastOrNull() is Rules) {
                                    backStack[backStack.lastIndex] = Rules(offerApplyRuleId = rule.id)
                                }
                            },
                            existingRule = prefillRule,
                            isEditing = isEditing,
                            allAccounts = accounts,
                            allCategories = categories
                        )
                    }

                    entry<AccountDetail> { key ->
                        com.pennywiseai.tracker.presentation.accounts.AccountDetailScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onAddBill = { backStack.navigate(AddTransaction(form = AddForm.SUBSCRIPTION)) },
                            onTransactionClick = { id ->
                                backStack.navigate(TransactionDetail(id))
                            },
                            onOpenTransactions = { account, start, end, currency ->
                                backStack.navigate(
                                    TransactionsWithFilter(
                                        period = com.pennywiseai.tracker.presentation.common.TimePeriod.CUSTOM.name,
                                        currency = currency,
                                        startDate = start.toEpochDay(),
                                        endDate = end.toEpochDay(),
                                        currencyOnly = true,
                                        allProfiles = true,
                                        account = account,
                                    )
                                )
                            }
                        )
                    }

                    entry<BudgetGroups> { key ->
                        com.pennywiseai.tracker.presentation.budgetgroups.BudgetGroupsScreen(
                            createGoalOnOpen = key.createGoal,
                            focusBudgetId = key.focusBudgetId,
                            onNavigateBack = {
                                backStack.pop(key)
                            },
                            onNavigateToGroupEdit = { groupId ->
                                backStack.navigate(BudgetGroupEdit(groupId))
                            },
                            onNavigateToHistory = { groupId, year, month ->
                                backStack.navigate(BudgetHistory(groupId, year, month))
                            },
                            onNavigateToExchangeRates = { backStack.navigate(ExchangeRates) },
                            onNavigateToCategory = { rows -> backStack.navigate(transactionsFor(rows)) },
                            onNavigateToGoal = { goalId ->
                                backStack.navigate(GoalDetail(goalId))
                            },
                            onNavigateToGoalEdit = { goalId ->
                                backStack.navigate(GoalEdit(goalId))
                            }
                        )
                    }

                    entry<GoalDetail> { key ->
                        com.pennywiseai.tracker.presentation.goals.GoalDetailScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onEdit = { goalId -> backStack.navigate(GoalEdit(goalId)) },
                            onShare = { goalId -> backStack.navigate(ShareStudio(kind = "GOAL", goalId = goalId)) },
                            onOpenTransaction = { transactionId ->
                                backStack.navigate(TransactionDetail(transactionId))
                            },
                            // Repeat for next year opens the new copy in place of this one.
                            onOpenGoal = { goalId ->
                                backStack.replaceLast(GoalDetail(goalId)) { it is GoalDetail }
                            }
                        )
                    }

                    entry<GoalEdit> { key ->
                        com.pennywiseai.tracker.presentation.goals.GoalEditScreen(
                            onNavigateBack = { backStack.pop(key) }
                        )
                    }

                    entry<Profiles> { key ->
                        com.pennywiseai.tracker.presentation.profiles.ProfilesScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onEditProfile = { profileId -> backStack.navigate(ProfileEdit(profileId)) },
                        )
                    }

                    entry<ProfileEdit> { key ->
                        com.pennywiseai.tracker.presentation.profiles.ProfileEditScreen(
                            onNavigateBack = { backStack.pop(key) }
                        )
                    }

                    entry<BudgetGroupEdit> { key ->
                        com.pennywiseai.tracker.presentation.budgetgroups.BudgetGroupEditScreen(
                            onNavigateBack = {
                                backStack.pop(key)
                            }
                        )
                    }

                    entry<BudgetHistory> { key ->
                        com.pennywiseai.tracker.presentation.budgetgroups.BudgetHistoryScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onNavigateToExchangeRates = { backStack.navigate(ExchangeRates) }
                        )
                    }

                    entry<Loans> { key ->
                        com.pennywiseai.tracker.presentation.loans.LoansScreen(
                            onNavigateBack = {
                                backStack.pop(key)
                            },
                            onNavigateToLoanDetail = { loanId ->
                                backStack.navigate(LoanDetail(loanId))
                            }
                        )
                    }

                    entry<Reimbursements> { key ->
                        com.pennywiseai.tracker.presentation.reimbursements.ReimbursementsScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onOpenTransaction = { id -> backStack.navigate(TransactionDetail(id)) }
                        )
                    }

                    entry<RecurringTransactions> { key ->
                        com.pennywiseai.tracker.presentation.recurring.RecurringTransactionsScreen(
                            onNavigateBack = {
                                backStack.pop(key)
                            }
                        )
                    }

                    entry<LoanDetail> { key ->
                        com.pennywiseai.tracker.presentation.loans.LoanDetailScreen(
                            onNavigateBack = {
                                backStack.pop(key)
                            },
                            onNavigateToTransactionDetail = { txId ->
                                backStack.navigate(TransactionDetail(txId))
                            }
                        )
                    }

                    entry<TransactionGroups> { key ->
                        com.pennywiseai.tracker.presentation.groups.TransactionGroupsScreen(
                            onNavigateBack = {
                                backStack.pop(key)
                            },
                            onNavigateToGroupDetail = { groupId ->
                                backStack.navigate(TransactionGroupDetail(groupId))
                            }
                        )
                    }

                    entry<TransactionGroupDetail> { key ->
                        com.pennywiseai.tracker.presentation.groups.TransactionGroupDetailScreen(
                            onNavigateBack = {
                                backStack.pop(key)
                            },
                            onNavigateToTransactionDetail = { txId ->
                                backStack.navigate(TransactionDetail(txId))
                            }
                        )
                    }

                    entry<ExchangeRates> { key ->
                        ExchangeRatesEntry(
                            onNavigateBack = {
                                backStack.pop(key)
                            }
                        )
                    }

                    entry<Review> { key ->
                        com.pennywiseai.tracker.presentation.review.PeriodReviewScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onShare = { kind, offset, today ->
                                backStack.navigate(
                                    ShareStudio(kind = "RECAP", reviewKind = kind.name, offset = offset, today = today.toEpochDay())
                                )
                            },
                            onOpenCategory = { category, currency, start, end ->
                                backStack.navigate(
                                    TransactionsWithFilter(
                                        category = category,
                                        period = com.pennywiseai.tracker.presentation.common.TimePeriod.CUSTOM.name,
                                        currency = currency,
                                        startDate = start.toEpochDay(),
                                        endDate = end.toEpochDay(),
                                        currencyOnly = true,
                                    )
                                )
                            }
                        )
                    }

                    entry<Insights> { key ->
                        com.pennywiseai.tracker.presentation.insights.InsightsScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onAction = { action -> backStack.navigate(insightDestination(action)) },
                            onOpenTransactions = { drill -> backStack.navigate(cycleTransactions(drill)) },
                        )
                    }

                    entry<SpendCalendar> { key ->
                        com.pennywiseai.tracker.presentation.calendar.SpendingCalendarScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onOpenTransactions = { day, currency ->
                                backStack.navigate(
                                    TransactionsWithFilter(
                                        period = com.pennywiseai.tracker.presentation.common.TimePeriod.CUSTOM.name,
                                        currency = currency,
                                        startDate = day.toEpochDay(),
                                        endDate = day.toEpochDay(),
                                        currencyOnly = true,
                                    )
                                )
                            },
                            onOpenBill = { source -> backStack.navigate(billDestination(source)) },
                        )
                    }

                    // Also a tab screen; here for an insight's "Open subscriptions" and a calendar bill's link.
                    entry<Subscriptions> { key ->
                        com.pennywiseai.tracker.presentation.subscriptions.SubscriptionsScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onAddSubscriptionClick = { backStack.navigate(AddTransaction(form = AddForm.SUBSCRIPTION)) },
                            onOpenTransaction = { backStack.navigate(TransactionDetail(it)) },
                            showBack = true,
                            focusBillId = key.focusBillId,
                        )
                    }

                    entry<Achievements> { key ->
                        com.pennywiseai.tracker.presentation.achievements.AchievementsScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onShare = { achievement ->
                                backStack.navigate(ShareStudio(kind = "ACHIEVEMENTS", achievement = achievement))
                            }
                        )
                    }

                    entry<NetWorth> { key ->
                        com.pennywiseai.tracker.presentation.accounts.NetWorthScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onAccountClick = { bankName, accountLast4 ->
                                backStack.navigate(AccountDetail(bankName, accountLast4))
                            },
                        )
                    }

                    // Also in a tab; here for the runway's "Open accounts", to set a balance.
                    entry<ManageAccounts> { key ->
                        com.pennywiseai.tracker.presentation.accounts.ManageAccountsScreen(
                            onNavigateBack = { backStack.pop(key) },
                            onNavigateToAddAccount = { backStack.navigate(AddAccount) },
                            onNavigateToBalanceHistory = { bankName, accountLast4 ->
                                backStack.navigate(BalanceHistory(bankName, accountLast4))
                            },
                            onNavigateToNetWorth = { backStack.navigate(NetWorth()) },
                            onNavigateToMissingAccounts = { backStack.navigate(missingAccountTransactions) },
                        )
                    }

                    entry<AddAccount> { key ->
                        com.pennywiseai.tracker.presentation.accounts.AddAccountScreen(
                            onNavigateBack = { backStack.pop(key) },
                        )
                    }

                    entry<BalanceHistory> { key ->
                        com.pennywiseai.tracker.presentation.accounts.BalanceHistoryScreen(
                            onNavigateBack = { backStack.pop(key) },
                        )
                    }

                    entry<ShareStudio> { key ->
                        com.pennywiseai.tracker.presentation.share.ShareStudioScreen(
                            onNavigateBack = { backStack.pop(key) }
                        )
                    }

                    entry<TransactionsWithFilter> { args ->
                        com.pennywiseai.tracker.presentation.transactions.TransactionsScreen(
                            initialCategory = args.category,
                            initialMerchant = args.merchant,
                            initialPeriod = args.period,
                            initialCurrency = args.currency,
                            initialCustomStartEpochDay = args.startDate,
                            initialCustomEndEpochDay = args.endDate,
                            currencyOnly = args.currencyOnly,
                            profilePinned = args.allProfiles || args.profilePinned,
                            initialProfileId = args.profileId.takeUnless { args.allProfiles },
                            initialTransactionType = args.type,
                            rowProfileId = args.rowProfileId,
                            excludedCategories = args.withoutCategories,
                            budgetScope = args.budgetScope,
                            initialAccount = args.account,
                            onNavigateBack = { backStack.pop(args) },
                            onTransactionClick = { transactionId ->
                                backStack.navigate(TransactionDetail(transactionId))
                            },
                            onAddTransactionClick = {
                                backStack.navigate(AddTransaction())
                            }
                        )
                    }
                }).letTouchesThroughOnceClosed { it in backStack }
            )
        }
    }
}

/**
 * A transaction's "More from" (its [merchant]) or "More in" (its [category]): all time, pinned to
 * its [currency] so the list neither follows the default currency nor converts in unified mode,
 * and kept to its [profileId] when one profile is selected, so the row itself is listed.
 */
internal fun relatedTransactions(merchant: String?, category: String?, currency: String, profileId: Long) = TransactionsWithFilter(
    category = category,
    merchant = merchant,
    period = com.pennywiseai.tracker.presentation.common.TimePeriod.ALL.name,
    currency = currency,
    currencyOnly = true,
    rowProfileId = profileId,
)

/**
 * The list behind an Insights cycle bar: the cycle's days in its own currency only (never
 * converted), the type view its spend was counted as, kept to the profile it was worked out in.
 */
internal fun cycleTransactions(drill: com.pennywiseai.tracker.presentation.insights.CycleDrillDown) = TransactionsWithFilter(
    period = com.pennywiseai.tracker.presentation.common.TimePeriod.CUSTOM.name,
    currency = drill.currency,
    startDate = drill.start.toEpochDay(),
    endDate = drill.end.toEpochDay(),
    currencyOnly = true,
    type = drill.type.name,
    profilePinned = true,
    profileId = drill.profileId,
)

/** Where an insight's button leads; the domain names the target, the app picks the screen. */
private fun insightDestination(action: InsightAction): NavKey = when (action) {
    InsightAction.OpenBudgets -> BudgetGroups()
    is InsightAction.OpenCategory -> TransactionsWithFilter(
        category = action.category,
        period = com.pennywiseai.tracker.presentation.common.TimePeriod.CUSTOM.name,
        currency = action.currency,
        startDate = action.start.toEpochDay(),
        endDate = action.end.toEpochDay(),
        currencyOnly = true,
    )
    is InsightAction.OpenTransaction -> TransactionDetail(action.transactionId)
    is InsightAction.OpenAccount -> AccountDetail(action.bankName, action.accountLast4)
    InsightAction.OpenSubscriptions -> Subscriptions()
    // Its dialog's "Open subscription": the bill itself, highlighted.
    is InsightAction.UpdatePrice -> Subscriptions(focusBillId = action.subscriptionId)
    InsightAction.OpenAccounts -> ManageAccounts
}

/** Where a bill on the calendar leads: the subscriptions, the recurring payments, or the card. */
private fun billDestination(source: com.pennywiseai.tracker.domain.spending.BillSource): NavKey = when (source) {
    com.pennywiseai.tracker.domain.spending.BillSource.Subscription -> Subscriptions()
    com.pennywiseai.tracker.domain.spending.BillSource.Recurring -> RecurringTransactions
    is com.pennywiseai.tracker.domain.spending.BillSource.Card -> AccountDetail(source.bankName, source.accountLast4)
}
