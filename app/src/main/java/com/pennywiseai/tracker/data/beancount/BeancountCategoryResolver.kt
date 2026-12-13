package com.pennywiseai.tracker.data.beancount

import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData
import com.pennywiseai.tracker.data.database.dao.CategoryDao
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class BeancountCategoryResolver @Inject constructor(
    private val categoryDao: CategoryDao
) {
    private val colorPalette = listOf(
        "#FC8019", "#5AC85A", "#37474F", "#FF9900", "#4CAF50",
        "#E50914", "#10847E", "#00D09C", "#6A4C93", "#673AB7",
        "#FF3278", "#00BCD4", "#0066CC", "#F7931A", "#1976D2"
    )

    /**
     * Resolves an incoming Beancount account (e.g. `Expenses:Needs:FoodAndDining` or `Income:Salary`)
     * or a transaction narration hint (e.g. `"Food & Dining"`) to a PennyWise category name.
     * If not present in the database, automatically creates it while strictly preserving distinct categories!
     */
    suspend fun resolveCategory(
        beancountAccount: String,
        narrationHint: String? = null,
        defaultIsIncome: Boolean = false,
        defaultIsInvestment: Boolean = false,
        createIfMissing: Boolean = true
    ): String {
        val existingCategories = categoryDao.getAllCategoriesList()

        // 1. Check narration hint first if present
        if (!narrationHint.isNullOrBlank()) {
            val trimmedHint = narrationHint.trim()
            val hintMatch = existingCategories.firstOrNull {
                it.name.equals(trimmedHint, ignoreCase = true) || isSingularPluralMatch(it.name, trimmedHint)
            }
            if (hintMatch != null) return hintMatch.name

            val seedHintMatch = DefaultCategoryData.ALL.firstOrNull {
                it.name.equals(trimmedHint, ignoreCase = true) || isSingularPluralMatch(it.name, trimmedHint)
            }
            if (seedHintMatch != null) {
                return findOrCreate(seedHintMatch.name, seedHintMatch.isIncome, seedHintMatch.isInvestment, seedHintMatch.colorHex, createIfMissing)
            }

            val hintNorm = trimmedHint.lowercase().replace("_", "").replace("&", "and").replace(" ", "").replace("-", "")
            val compactDbMatch = existingCategories.firstOrNull {
                val dbNorm = it.name.lowercase().replace("_", "").replace("&", "and").replace(" ", "").replace("-", "")
                dbNorm == hintNorm || isSingularPluralMatch(dbNorm, hintNorm)
            }
            if (compactDbMatch != null) return compactDbMatch.name

            val compactSeedMatch = DefaultCategoryData.ALL.firstOrNull {
                val sNorm = it.name.lowercase().replace("_", "").replace("&", "and").replace(" ", "").replace("-", "")
                sNorm == hintNorm || isSingularPluralMatch(sNorm, hintNorm)
            }
            if (compactSeedMatch != null) {
                return findOrCreate(compactSeedMatch.name, compactSeedMatch.isIncome, compactSeedMatch.isInvestment, compactSeedMatch.colorHex, createIfMissing)
            }

            if (beancountAccount.endsWith(":General", ignoreCase = true) || beancountAccount.equals("General", ignoreCase = true)) {
                val colorHex = colorPalette[abs(trimmedHint.hashCode()) % colorPalette.size]
                return findOrCreate(trimmedHint, defaultIsIncome, defaultIsInvestment, colorHex, createIfMissing)
            }
        }

        // 2. Parse Beancount account leaf
        val segments = beancountAccount.split(":")
        val rawLeaf = if (segments.isNotEmpty()) {
            val last = segments.last().trim()
            if (segments.size <= 2 && (last.equals("Needs", ignoreCase = true) || last.equals("Wants", ignoreCase = true))) {
                "General"
            } else {
                last
            }
        } else "General"
        // Strip any snake_case prefix if present (e.g. "prefix_fooddrink" -> "fooddrink")
        val cleanLeaf = rawLeaf.replace(Regex("""^[a-z]+_"""), "")
        val withSpaces = splitPascalCase(cleanLeaf.replace("_", " ").trim())
        val withAmpersand = withSpaces.replace(Regex("""(?i)\band\b"""), "&").replace(Regex("""\s*&\s*"""), " & ").trim()

        // 3. Exact or case-insensitive match against existing DB categories
        val directMatch = existingCategories.firstOrNull {
            it.name.equals(cleanLeaf, ignoreCase = true) ||
                it.name.equals(withSpaces, ignoreCase = true) ||
                it.name.equals(withAmpersand, ignoreCase = true) ||
                isSingularPluralMatch(it.name, cleanLeaf) ||
                isSingularPluralMatch(it.name, withSpaces)
        }
        if (directMatch != null) {
            return directMatch.name
        }

        // 4. Compact match against existing DB categories (ignoring case, spaces, &, and 'and')
        val leafNormalized = cleanLeaf.lowercase().replace("_", "").replace("&", "and").replace(" ", "").replace("-", "")
        val compactDbMatch = existingCategories.firstOrNull {
            val dbNorm = it.name.lowercase().replace("_", "").replace("&", "and").replace(" ", "").replace("-", "")
            dbNorm == leafNormalized || isSingularPluralMatch(dbNorm, leafNormalized)
        }
        if (compactDbMatch != null) {
            return compactDbMatch.name
        }

        // 5. Smart generic synonyms / token matching
        val synonymTarget = matchGenericSynonym(leafNormalized)
        if (synonymTarget != null) {
            val synonymDbMatch = existingCategories.firstOrNull {
                it.name.equals(synonymTarget, ignoreCase = true) || isSingularPluralMatch(it.name, synonymTarget)
            }
            if (synonymDbMatch != null) {
                return synonymDbMatch.name
            }
            val seedSynonymMatch = DefaultCategoryData.ALL.firstOrNull {
                it.name.equals(synonymTarget, ignoreCase = true) || isSingularPluralMatch(it.name, synonymTarget)
            }
            if (seedSynonymMatch != null) {
                return findOrCreate(seedSynonymMatch.name, seedSynonymMatch.isIncome, seedSynonymMatch.isInvestment, seedSynonymMatch.colorHex, createIfMissing)
            }
        }

        // 6. Check DefaultCategoryData seeds directly
        val seedMatch = DefaultCategoryData.ALL.firstOrNull {
            val seedNorm = it.name.lowercase().replace("_", "").replace("&", "and").replace(" ", "").replace("-", "")
            it.name.equals(withAmpersand, ignoreCase = true) ||
                it.name.equals(withSpaces, ignoreCase = true) ||
                seedNorm == leafNormalized ||
                isSingularPluralMatch(it.name, cleanLeaf) ||
                isSingularPluralMatch(it.name, withSpaces) ||
                isSingularPluralMatch(seedNorm, leafNormalized)
        }
        if (seedMatch != null) {
            return findOrCreate(seedMatch.name, seedMatch.isIncome, seedMatch.isInvestment, seedMatch.colorHex, createIfMissing)
        }

        // 7. Strict preservation: Preserve distinct category without collapsing into generic buckets
        val preservedCategoryName = toTitleCase(withSpaces)
        val isIncome = beancountAccount.startsWith("Income:", ignoreCase = true) || defaultIsIncome
        val isInvestment = beancountAccount.startsWith("Assets:Investments:", ignoreCase = true) || defaultIsInvestment
        val colorHex = colorPalette[abs(preservedCategoryName.hashCode()) % colorPalette.size]

        return findOrCreate(preservedCategoryName, isIncome, isInvestment, colorHex, createIfMissing)
    }

    private suspend fun findOrCreate(
        name: String,
        isIncome: Boolean,
        isInvestment: Boolean,
        colorHex: String,
        createIfMissing: Boolean
    ): String {
        if (!createIfMissing) return name
        val existing = categoryDao.getAllCategoriesList().firstOrNull {
            it.name.equals(name, ignoreCase = true) || isSingularPluralMatch(it.name, name)
        }
        if (existing != null) return existing.name

        val seed = DefaultCategoryData.ALL.firstOrNull { it.name.equals(name, ignoreCase = true) }
        val defaultTag = if (!isIncome && !isInvestment) (seed?.defaultTag ?: "WANTS") else null
        val newCategory = CategoryEntity(
            id = 0,
            name = name,
            color = colorHex,
            isIncome = isIncome,
            isInvestment = isInvestment,
            defaultTag = defaultTag,
            isSystem = false
        )
        categoryDao.insertCategory(newCategory)
        return name
    }

    private fun isSingularPluralMatch(name1: String, name2: String): Boolean {
        val s1 = name1.trim().lowercase()
        val s2 = name2.trim().lowercase()
        if (s1 == s2) return true
        if (s1.removeSuffix("s") == s2 || s2.removeSuffix("s") == s1) return true
        if (s1.removeSuffix("es") == s2 || s2.removeSuffix("es") == s1) return true
        return false
    }

    private fun matchGenericSynonym(leafNormalized: String): String? {
        return when {
            leafNormalized == "refund" || leafNormalized == "refunds" -> "Refund"
            leafNormalized == "reimbursement" || leafNormalized == "reimbursements" -> "Reimbursement"
            leafNormalized == "reward" || leafNormalized == "rewards" -> "Rewards"
            leafNormalized == "interest" || leafNormalized == "interests" -> "Interest"

            leafNormalized.contains("fooddrink") || leafNormalized.contains("foodanddrink") ||
                leafNormalized.contains("foodanddining") || leafNormalized.contains("fooddining") ||
                leafNormalized == "food" || leafNormalized == "dining" || leafNormalized.contains("restaurant") -> "Food & Dining"

            leafNormalized.contains("groceries") || leafNormalized.contains("grocery") ||
                leafNormalized.contains("supermarket") -> "Groceries"

            // Strictly only match accounts containing "bill", "bills", "utility", "utilities", or "recharge"
            leafNormalized.contains("bill") || leafNormalized.contains("utility") ||
                leafNormalized.contains("utilities") || leafNormalized == "recharge" -> "Bills & Utilities"

            leafNormalized.contains("personalcare") || leafNormalized == "salon" ||
                leafNormalized == "fitness" -> "Personal Care"
            leafNormalized.contains("shopping") || leafNormalized.contains("ecommerce") -> "Shopping"
            leafNormalized.contains("transportation") || leafNormalized == "commute" ||
                leafNormalized == "transit" || leafNormalized == "cab" -> "Travel"

            leafNormalized.contains("healthcare") || leafNormalized == "health" ||
                leafNormalized.contains("medical") || leafNormalized.contains("pharmacy") -> "Healthcare"

            leafNormalized.contains("entertainment") || leafNormalized.contains("movies") ||
                leafNormalized.contains("cinema") -> "Entertainment"

            leafNormalized == "salary" || leafNormalized == "payroll" -> "Salary"
            leafNormalized.contains("mutualfund") -> "Mutual Funds"
            leafNormalized == "fixeddeposits" || leafNormalized == "fixeddeposit" || leafNormalized == "fd" -> "Fixed Deposits"
            leafNormalized == "directstocks" || leafNormalized == "stocks" || leafNormalized == "shares" -> "Direct Stocks"
            leafNormalized == "crypto" || leafNormalized == "bitcoin" -> "Crypto"
            leafNormalized == "fando" || leafNormalized == "fno" || leafNormalized == "fo" -> "F&O"
            leafNormalized.contains("investment") -> "Investments"

            else -> null
        }
    }

    private fun splitPascalCase(text: String): String {
        return text.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), " ")
            .replace(Regex("(?<=[A-Z])(?=[A-Z][a-z])"), " ")
            .trim()
    }

    private fun toTitleCase(text: String): String {
        return text.split(" ").filter { it.isNotBlank() }.joinToString(" ") { word ->
            word.lowercase().replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
    }
}
