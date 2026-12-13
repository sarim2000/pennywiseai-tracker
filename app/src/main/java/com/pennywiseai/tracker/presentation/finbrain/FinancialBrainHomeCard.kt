package com.pennywiseai.tracker.presentation.finbrain

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.domain.finbrain.FinBrainSnapshot
import com.pennywiseai.tracker.domain.finbrain.HealthSeverity
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal

@Composable
fun FinancialBrainHomeCard(
    snapshot: FinBrainSnapshot,
    isDemoMode: Boolean,
    onOpenEligibility: () -> Unit,
    modifier: Modifier = Modifier
) {
    val profile = snapshot.profile
    val currency = snapshot.currencyCode
    val needsSetup = !isDemoMode && !profile.isProfileComplete

    Card(
        onClick = onOpenEligibility,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (needsSetup) {
                Text(stringResource(R.string.home_section_financial_brain), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.fin_brain_quick_setup_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FilledTonalButton(onClick = onOpenEligibility, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.fin_brain_quick_setup_button))
                }
            } else if (!profile.enabled && !isDemoMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.fin_brain_paused_title), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.fin_brain_paused_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(onClick = onOpenEligibility) {
                        Text(stringResource(R.string.fin_brain_open))
                    }
                }
            } else {
                val worstSeverity = listOf(
                    snapshot.health.emergencyRunwaySeverity,
                    snapshot.health.fixedCostSeverity,
                    snapshot.health.surplusSeverity
                ).maxByOrNull { it.ordinal } ?: HealthSeverity.HEALTHY

                val (badgeLabel, badgeContainer, badgeText) = when (worstSeverity) {
                    HealthSeverity.HEALTHY -> Triple(
                        stringResource(R.string.fin_brain_health_healthy),
                        MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    HealthSeverity.WARNING -> Triple(
                        stringResource(R.string.fin_brain_health_watch),
                        MaterialTheme.colorScheme.tertiaryContainer,
                        MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    HealthSeverity.CRITICAL -> Triple(
                        stringResource(R.string.fin_brain_health_critical),
                        MaterialTheme.colorScheme.errorContainer,
                        MaterialTheme.colorScheme.onErrorContainer
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.home_section_financial_brain), style = MaterialTheme.typography.titleMedium)
                    Surface(
                        color = badgeContainer,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = badgeText,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                val wallet = snapshot.walletHistory.currentWallet
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            stringResource(R.string.fin_brain_wants_wallet_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (wallet >= 0.0) {
                                CurrencyFormatter.formatCurrency(BigDecimal.valueOf(wallet), currency)
                            } else {
                                "-${CurrencyFormatter.formatCurrency(BigDecimal.valueOf(-wallet), currency)}"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = if (wallet >= 0.0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            stringResource(R.string.fin_brain_emergency_runway_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${String.format("%.1f", snapshot.health.emergencyRunwayMonths)} / 7.0 mo",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                val remainingThisMonth = (snapshot.effectiveWants50 - snapshot.currentMonthAggregate.wants)
                    .coerceAtLeast(0.0)
                if (snapshot.effectiveWants50 > 0.0) {
                    val formattedWants = CurrencyFormatter.formatCurrency(BigDecimal.valueOf(remainingThisMonth), currency)
                    Text(
                        text = if (snapshot.upcomingBillsRemainingThisMonth > 0.0) {
                            val formattedBills = CurrencyFormatter.formatCurrency(BigDecimal.valueOf(snapshot.upcomingBillsRemainingThisMonth), currency)
                            stringResource(R.string.fin_brain_wants_left_with_bills, formattedWants, formattedBills)
                        } else {
                            stringResource(R.string.fin_brain_wants_left, formattedWants)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                FilledTonalButton(onClick = onOpenEligibility, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_financial_brain_title))
                }
            }
        }
    }
}
