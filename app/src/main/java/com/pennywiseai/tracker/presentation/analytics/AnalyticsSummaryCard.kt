package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.utils.AppDates

import androidx.compose.ui.res.pluralStringResource
import com.pennywiseai.tracker.R
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Receipt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pennywiseai.tracker.ui.components.CategoryIcon
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.domain.spending.SpendForecast
import java.math.BigDecimal
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.utils.AmountPrivacy

@Composable
fun AnalyticsSummaryCard(
    totalAmount: BigDecimal,
    transactionCount: Int,
    averageAmount: BigDecimal,
    topCategory: String?,
    topCategoryPercentage: Float,
    currency: String,
    isLoading: Boolean = false,
    forecast: SpendForecast? = null,
    isAmountMasked: Boolean = false,
    onUnlock: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    // Animate alpha on load: 0 → 1
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }

    val loadAlpha by animateFloatAsState(
        targetValue = if (visible && !isLoading) 1f else if (isLoading) 0.5f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "summary_alpha"
    )

    PennyWiseCardV2(
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Dimensions.Padding.content)
                .alpha(loadAlpha)
        ) {
            // Top Row - Total and Transaction Count Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                // Total Amount - bolder typography
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .then(if (isAmountMasked && onUnlock != null) Modifier.clickable(onClick = onUnlock) else Modifier)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.analytics_summary_total),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            letterSpacing = 1.sp
                        )
                        if (isAmountMasked) {
                            Spacer(modifier = Modifier.width(Spacing.xxs))
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Unlock",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    val formattedTotal = if (isAmountMasked) AmountPrivacy.MASK else CurrencyFormatter.formatCurrency(totalAmount, currency)
                    val isLongAmount = formattedTotal.length > 14
                    Text(
                        text = formattedTotal,
                        style = if (isLongAmount) {
                            MaterialTheme.typography.headlineMedium
                        } else {
                            MaterialTheme.typography.headlineLarge
                        },
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Clip
                    )
                }

                // Transaction Count - styled pill badge
                Box(
                    modifier = Modifier
                        .background(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(Spacing.sm)
                        )
                        .padding(horizontal = Spacing.sm, vertical = Spacing.xs)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Receipt,
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.small),
                            tint = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Text(
                            text = pluralStringResource(R.plurals.analytics_summary_txns, transactionCount, transactionCount),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(Spacing.md))
            HorizontalDivider(
                thickness = Dimensions.Component.dividerThicknessEmphasis,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
            Spacer(modifier = Modifier.height(Spacing.md))

            // Bottom Row - Average and Top Category
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Average Amount with /day suffix
                Column {
                    Text(
                        text = stringResource(R.string.analytics_summary_average),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        letterSpacing = 1.sp
                    )
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = if (isAmountMasked) {
                                AmountPrivacy.MASK
                            } else if (transactionCount > 0) {
                                CurrencyFormatter.formatCurrency(averageAmount, currency)
                            } else {
                                CurrencyFormatter.formatCurrency(BigDecimal.ZERO, currency)
                            },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.analytics_summary_per_day),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 2.dp)
                        )
                    }
                }

                // Top Category Pill
                if (!isAmountMasked && topCategory != null && topCategoryPercentage > 0) {
                    val categoryInfo = CategoryMapping.categories[topCategory]
                        ?: CategoryMapping.categories["Others"]!!

                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = stringResource(R.string.analytics_summary_percent_of_total, topCategoryPercentage.toInt()),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                        Row(
                            modifier = Modifier
                                .background(
                                    color = CategoryMapping.colorFor(topCategory).copy(alpha = 0.15f),
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                        ) {
                            CategoryIcon(
                                category = topCategory,
                                size = 16.dp,
                                tint = CategoryMapping.colorFor(topCategory)
                            )
                            Text(
                                text = categoryLabel(topCategory),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            if (!isAmountMasked) {
                forecast?.let { ForecastSection(it) }
            }
        }
    }
}

/** Month-end forecast under the summary, with the "above your usual" note when it applies. */
@Composable
private fun ForecastSection(forecast: SpendForecast) {
    Spacer(modifier = Modifier.height(Spacing.md))
    HorizontalDivider(
        thickness = Dimensions.Component.dividerThicknessEmphasis,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    )
    Spacer(modifier = Modifier.height(Spacing.md))
    Text(
        text = stringResource(
            R.string.analytics_forecast_for,
            forecast.periodEnd.format(AppDates.dayMonthFormatter())
        ).uppercase(),
        style = PennyWiseText.overline,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
        text = CurrencyFormatter.formatCurrency(forecast.projected, forecast.currency),
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface
    )
    val over = forecast.overUsual ?: return
    Spacer(modifier = Modifier.height(Spacing.sm))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(Spacing.sm)
            )
            .padding(horizontal = Spacing.smd, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs)
    ) {
        Text(
            text = stringResource(
                R.string.analytics_forecast_above_usual,
                CurrencyFormatter.formatCurrency(over, forecast.currency)
            ),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.expense
        )
        forecast.dailyToStayAtUsual?.let { daily ->
            Text(
                text = stringResource(
                    R.string.analytics_forecast_stay_under,
                    CurrencyFormatter.formatCurrency(daily, forecast.currency),
                    CurrencyFormatter.formatCurrency(forecast.usual!!, forecast.currency)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
