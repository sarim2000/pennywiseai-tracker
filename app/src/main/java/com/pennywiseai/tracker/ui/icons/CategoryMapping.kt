package com.pennywiseai.tracker.ui.icons

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.MoneyOff
import androidx.compose.material.icons.filled.MovieFilter
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.VolunteerActivism
import androidx.compose.material.icons.filled.Work
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.pennywiseai.shared.domain.mapping.SharedCategoryMapping
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.builtinKey

/**
 * Category visual properties (icons, colors) for Android UI.
 * Keyword-based categorization is delegated to SharedCategoryMapping.
 */
object CategoryMapping {

    data class CategoryInfo(
        @StringRes val label: Int,
        val icon: ImageVector,
        val color: Color
    )

    /** What the user set on a CategoryEntity: its color and optional icon. */
    data class UserStyle(
        val colorHex: String,
        /** The stored `icon`: a keyboard emoji (#760) or a [CategoryIconLibrary] pick. */
        val icon: String?,
        /** Original name of a renamed built-in (#823); null otherwise. */
        val builtinKey: String? = null,
        /** True when [colorHex] is the user's choice rather than a built-in's seed. */
        val customColor: Boolean = true,
        /** A built-in still on its original name — the only kind shown translated. */
        val isBuiltin: Boolean = false
    )

    /**
     * Name → user style, mirrored from the categories table by
     * [com.pennywiseai.tracker.PennyWiseApplication] so the many non-ViewModel
     * icon call sites (BrandIcon, CategoryIcon, IconProvider) can resolve a
     * custom category without plumbing a map through every screen.
     */
    val userStyles = mutableStateMapOf<String, UserStyle>()

    /**
     * Translated name of an un-renamed built-in, or null to show [name] as stored.
     * Storage, rules, budgets and backups all keep the English key; only display
     * changes. A user's own name (a custom category or a renamed built-in, #823)
     * is never translated.
     */
    @StringRes
    fun labelRes(name: String): Int? = labelRes(name, userStyles[name]?.isBuiltin)

    /** [isBuiltin] null = no category row by that name (e.g. the non-seeded "Tax"). */
    @StringRes
    private fun labelRes(name: String, isBuiltin: Boolean?): Int? =
        if (isBuiltin == false) null else builtins[name]?.label

    /** [labelRes] for non-Compose callers (widgets, workers, notifications). */
    fun label(context: Context, name: String): String =
        labelRes(name)?.let(context::getString) ?: name

    /**
     * [label] decided from rows the caller already loaded. A background process
     * (widget refresh, incoming SMS) may run before [userStyles] is mirrored, and
     * an unmirrored custom "Groceries" would otherwise be shown translated.
     */
    fun label(context: Context, name: String, categories: List<CategoryEntity>): String =
        labelRes(name, categories)?.let(context::getString) ?: name

    @StringRes
    fun labelRes(name: String, categories: List<CategoryEntity>): Int? =
        labelRes(name, categories.firstOrNull { it.name == name }?.let { it.builtinKey == it.name })

    fun emojiFor(name: String): String? = CategoryIconLibrary.emojiFor(userStyles[name]?.icon)

    /** The icon the user picked for [name] from the icon picker, if any. */
    fun pickedIconFor(name: String): ImageVector? = CategoryIconLibrary.vectorFor(userStyles[name]?.icon)

    /**
     * Resolves the display color for a category. Prefers the user's assigned color
     * ([overrideHex], e.g. "#4CAF50" from CategoryEntity), then the built-in palette,
     * then gray — so user-created categories no longer render gray in Analytics (#586).
     */
    fun colorFor(name: String, overrideHex: String? = null): Color {
        if (!overrideHex.isNullOrBlank()) {
            runCatching { Color(android.graphics.Color.parseColor(overrideHex)) }
                .getOrNull()?.let { return it }
        }
        val userColor = userStyles[name]?.colorHex?.let { hex -> runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrNull() }
        if (userColor != null && userStyles[name]?.customColor == true) return userColor
        return categories[name]?.color ?: userColor ?: Color.Gray
    }

    /**
     * Built-in icon/colour by name. A renamed built-in (#823) is found through its
     * original name, carried in [userStyles], so every `categories[name]` call site
     * keeps working after a rename.
     */
    val categories: Map<String, CategoryInfo> by lazy {
        object : Map<String, CategoryInfo> by builtins {
            // Identity first: a built-in renamed to another's freed name keeps its own icon.
            override fun get(key: String): CategoryInfo? =
                userStyles[key]?.builtinKey?.let { builtins[it] } ?: builtins[key]
            override fun containsKey(key: String): Boolean = get(key) != null
        }
    }

    /** A built-in's own icon by its original name; null for any other name. */
    fun builtinIcon(key: String): ImageVector? = builtins[key]?.icon

    private val builtins = mapOf(
        "Food & Dining" to CategoryInfo(
            label = R.string.category_food_dining,
            icon = Icons.Default.Restaurant,
            color = Color(0xFFFC8019)
        ),
        "Groceries" to CategoryInfo(
            label = R.string.category_groceries,
            icon = Icons.Default.ShoppingCart,
            color = Color(0xFF5AC85A)
        ),
        "Transportation" to CategoryInfo(
            label = R.string.category_transportation,
            icon = Icons.Default.DirectionsCar,
            color = Color(0xFF000000)
        ),
        "Shopping" to CategoryInfo(
            label = R.string.category_shopping,
            icon = Icons.Default.ShoppingBag,
            color = Color(0xFFFF9900)
        ),
        "Bills & Utilities" to CategoryInfo(
            label = R.string.category_bills_utilities,
            icon = Icons.Default.Receipt,
            color = Color(0xFF4CAF50)
        ),
        "Entertainment" to CategoryInfo(
            label = R.string.category_entertainment,
            icon = Icons.Default.MovieFilter,
            color = Color(0xFFE50914)
        ),
        "Healthcare" to CategoryInfo(
            label = R.string.category_healthcare,
            icon = Icons.Default.LocalHospital,
            color = Color(0xFF10847E)
        ),
        "Investments" to CategoryInfo(
            label = R.string.category_investments,
            icon = Icons.AutoMirrored.Filled.TrendingUp,
            color = Color(0xFF00D09C)
        ),
        "Banking" to CategoryInfo(
            label = R.string.category_banking,
            icon = Icons.Default.AccountBalance,
            color = Color(0xFF004C8F)
        ),
        "Personal Care" to CategoryInfo(
            label = R.string.category_personal_care,
            icon = Icons.Default.Face,
            color = Color(0xFF6A4C93)
        ),
        "Education" to CategoryInfo(
            label = R.string.category_education,
            icon = Icons.Default.School,
            color = Color(0xFF673AB7)
        ),
        "Mobile" to CategoryInfo(
            label = R.string.category_mobile,
            icon = Icons.Default.Smartphone,
            color = Color(0xFF2A3890)
        ),
        "Fitness" to CategoryInfo(
            label = R.string.category_fitness,
            icon = Icons.Default.FitnessCenter,
            color = Color(0xFFFF3278)
        ),
        "Insurance" to CategoryInfo(
            label = R.string.category_insurance,
            icon = Icons.Default.Shield,
            color = Color(0xFF0066CC)
        ),
        "Tax" to CategoryInfo(
            label = R.string.category_tax,
            icon = Icons.Default.AccountBalanceWallet,
            color = Color(0xFF795548)
        ),
        "Bank Charges" to CategoryInfo(
            label = R.string.category_bank_charges,
            icon = Icons.Default.MoneyOff,
            color = Color(0xFF9E9E9E)
        ),
        "Credit Card Payment" to CategoryInfo(
            label = R.string.category_credit_card_payment,
            icon = Icons.Default.CreditCard,
            color = Color(0xFF1976D2)
        ),
        "Salary" to CategoryInfo(
            label = R.string.category_salary,
            icon = Icons.Default.Payments,
            color = Color(0xFF4CAF50)
        ),
        "Income" to CategoryInfo(
            label = R.string.category_income,
            icon = Icons.Default.AddCircle,
            color = Color(0xFF4CAF50)
        ),
        "Rent" to CategoryInfo(
            label = R.string.category_rent,
            icon = Icons.Default.Home,
            color = Color(0xFF7E57C2)
        ),
        "Subscriptions" to CategoryInfo(
            label = R.string.category_subscriptions,
            icon = Icons.Default.Autorenew,
            color = Color(0xFF5C6BC0)
        ),
        "Gifts" to CategoryInfo(
            label = R.string.category_gifts,
            icon = Icons.Default.CardGiftcard,
            color = Color(0xFFF9A825)
        ),
        "Charity" to CategoryInfo(
            label = R.string.category_charity,
            icon = Icons.Default.VolunteerActivism,
            color = Color(0xFFE57373)
        ),
        "Freelance" to CategoryInfo(
            label = R.string.category_freelance,
            icon = Icons.Default.Work,
            color = Color(0xFF1E88E5)
        ),
        "Travel" to CategoryInfo(
            label = R.string.category_travel,
            icon = Icons.Default.Flight,
            color = Color(0xFF00BCD4)
        ),
        "Others" to CategoryInfo(
            label = R.string.category_others,
            icon = Icons.Default.Category,
            color = Color(0xFF757575)
        )
    )

    /**
     * Get category for a merchant name.
     * Delegates to SharedCategoryMapping (single source of truth).
     */
    fun getCategory(merchantName: String): String {
        return SharedCategoryMapping.getCategory(merchantName)
    }
}

/** A category name as the user should read it: built-ins in the app's language. */
@Composable
fun categoryLabel(name: String): String =
    CategoryMapping.labelRes(name)?.let { stringResource(it) } ?: name

/**
 * Icon provider with fallback mechanism
 */
object IconProvider {

    /**
     * One icon for a transaction: the merchant's bundled logo when there is one,
     * else [getCategoryIcon]. Where a logo wins, a transaction row shows the
     * category as a small badge on it (TransactionAvatar).
     */
    fun getTransactionIcon(merchantName: String, category: String?): IconResource =
        BrandIcons.getIconResource(merchantName)?.let { IconResource.DrawableResource(it) }
            ?: getCategoryIcon(merchantName, category)

    /**
     * The category's own glyph, never a logo: the user's emoji or picked icon, else the
     * built-in's. A blank or "Uncategorized" [category] is derived from the merchant name;
     * a name this build doesn't know falls back to Others' icon.
     */
    fun getCategoryIcon(merchantName: String, category: String?): IconResource.Glyph {
        val effectiveCategory = if (category.isValidCategoryOverride()) category!!
        else CategoryMapping.getCategory(merchantName)

        CategoryMapping.emojiFor(effectiveCategory)?.let {
            return IconResource.Emoji(it, CategoryMapping.colorFor(effectiveCategory))
        }
        val categoryInfo = CategoryMapping.categories[effectiveCategory]
            ?: CategoryMapping.categories["Others"]!!

        return IconResource.VectorIcon(
            icon = CategoryMapping.pickedIconFor(effectiveCategory) ?: categoryInfo.icon,
            // A user category keeps its own color; unknown names fall back to Others'.
            tint = if (effectiveCategory in CategoryMapping.userStyles) CategoryMapping.colorFor(effectiveCategory)
            else categoryInfo.color
        )
    }
}

/**
 * Sealed class for different icon types
 */
sealed class IconResource {
    data class DrawableResource(val resId: Int) : IconResource()

    /** A glyph drawn in [tint], a category's or a status's colour. */
    sealed class Glyph : IconResource() {
        abstract val tint: Color
    }
    data class VectorIcon(val icon: ImageVector, override val tint: Color) : Glyph()
    /** A user-picked emoji for a category (#760); [tint] is the category color. */
    data class Emoji(val emoji: String, override val tint: Color) : Glyph()
}

/**
 * Returns true if this category string represents a valid override
 * (non-null, non-blank, not the "Uncategorized" sentinel).
 */
internal fun String?.isValidCategoryOverride(): Boolean =
    !this.isNullOrBlank() && !this.equals("Uncategorized", ignoreCase = true)
