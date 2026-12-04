// S1 spike code: Navigation 3 keys for the spike screens. The real keys move to
// core/navigation in M7.1.
package com.pennywiseai.ios.spike

import androidx.navigation3.runtime.NavKey
import androidx.savedstate.serialization.SavedStateConfiguration
import com.pennywiseai.ios.RootTab
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

@Serializable
internal data object HomeKey : NavKey

@Serializable
internal data object TransactionsKey : NavKey

@Serializable
internal data object PlanKey : NavKey

@Serializable
internal data object InsightsKey : NavKey

@Serializable
internal data object ChatKey : NavKey

@Serializable
internal data class TransactionDetailKey(val id: Long) : NavKey

@Serializable
internal data object SettingsKey : NavKey

/**
 * Kotlin/Native has no reflection, so every key's serializer is registered
 * here; rememberNavBackStack refuses the default configuration.
 */
internal val SpikeSavedStateConfiguration = SavedStateConfiguration {
    serializersModule = SerializersModule {
        polymorphic(NavKey::class) {
            subclass(HomeKey::class)
            subclass(TransactionsKey::class)
            subclass(PlanKey::class)
            subclass(InsightsKey::class)
            subclass(ChatKey::class)
            subclass(TransactionDetailKey::class)
            subclass(SettingsKey::class)
        }
    }
}

internal fun rootKeyOf(tab: RootTab): NavKey = when (tab) {
    RootTab.Home -> HomeKey
    RootTab.Transactions -> TransactionsKey
    RootTab.Plan -> PlanKey
    RootTab.Insights -> InsightsKey
}

internal val rootKeys: Set<NavKey> = setOf(HomeKey, TransactionsKey, PlanKey, InsightsKey, ChatKey)
