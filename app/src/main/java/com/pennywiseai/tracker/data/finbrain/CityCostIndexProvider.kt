package com.pennywiseai.tracker.data.finbrain

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.pennywiseai.tracker.domain.finbrain.BudgetingModelCatalog
import com.pennywiseai.tracker.domain.finbrain.CityCostSnapshot
import com.pennywiseai.tracker.domain.finbrain.CityCostSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Optional read-only fetcher for public Numbeo cost-of-living indices.
 *
 * Privacy & offline contract:
 * - Only sends `(cityName, countryName)` via the public URL path; ZERO user financial,
 *   account, transaction, or profile data is ever passed or transmitted.
 * - Gracefully returns null if offline, INTERNET permission is revoked (`SecurityException`),
 *   HTTP fails, or an anti-bot/CAPTCHA page is encountered (never attempts bypass).
 */
@Singleton
class CityCostIndexProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient
) {

    fun hasInternetConnection(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    suspend fun fetchPublicCityIndices(
        cityName: String,
        countryName: String
    ): CityCostSnapshot? = withContext(Dispatchers.IO) {
        if (!hasInternetConnection()) return@withContext null
        val slug = toNumbeoCitySlug(cityName) ?: return@withContext null
        val url = "https://www.numbeo.com/cost-of-living/in/$slug"

        try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME}-Offline-Advisor/1.0")
                .header("Accept", "text/html")
                .get()
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val html = response.body.string()
                parseNumbeoHtml(
                    html = html,
                    cityName = cityName,
                    countryName = countryName,
                    nowEpochMs = System.currentTimeMillis()
                )
            }
        } catch (_: SecurityException) {
            // INTERNET permission removed by user/OS — fall back silently.
            null
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseNumbeoHtml(
        html: String,
        cityName: String,
        countryName: String,
        nowEpochMs: Long
    ): CityCostSnapshot? {
        if (html.isBlank()) return null
        val lower = html.lowercase(Locale.ROOT)
        // Stop immediately on anti-bot / challenge responses; never attempt bypass.
        if (lower.contains("cf-turnstile") ||
            lower.contains("captcha") ||
            lower.contains("verify you are human") ||
            lower.contains("access denied")
        ) {
            return null
        }

        val coli = extractIndex(html, "Cost of Living Index")
        val rent = extractIndex(html, "Rent Index")
        val groceries = extractIndex(html, "Groceries Index")
        val restaurant = extractIndex(html, "Restaurant Price Index")
        if (coli == null && rent == null) return null

        val tier = BudgetingModelCatalog.tierFromNumbeoIndices(
            country = countryName,
            costOfLivingIndex = coli,
            rentIndex = rent
        )
        return CityCostSnapshot(
            cityName = cityName,
            country = countryName,
            tier = tier,
            costOfLivingIndex = coli,
            rentIndex = rent,
            groceriesIndex = groceries,
            restaurantIndex = restaurant,
            source = CityCostSource.NUMBEO_LIVE,
            updatedAtEpochMs = nowEpochMs
        )
    }

    internal fun toNumbeoCitySlug(cityName: String): String? {
        val cleaned = cityName.trim()
            .replace(Regex("[^A-Za-z0-9\\s-]"), "")
            .replace(Regex("\\s+"), "-")
        return cleaned.takeIf { it.isNotBlank() }
    }

    private fun extractIndex(html: String, label: String): Double? {
        val pattern = Regex(
            pattern = "${Regex.escape(label)}\\s*:\\s*(?:</span>|<[^>]+>|\\s)*([0-9]+(?:\\.[0-9]+)?)",
            option = RegexOption.IGNORE_CASE
        )
        return pattern.find(html)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
    }
}
