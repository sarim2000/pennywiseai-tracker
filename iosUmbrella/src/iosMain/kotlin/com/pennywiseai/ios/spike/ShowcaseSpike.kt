// S1 spike code: the rendering checks from the S1 list (Haze blur, MaterialShapes,
// wavy progress, Google Sans Flex axes, Arabic fallback, Dynamic Type), and the
// Plan tab. Replaced by the feature modules in M8.
package com.pennywiseai.ios.spike

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pennywiseai.ios.resources.Res
import com.pennywiseai.ios.resources.google_sans_flex
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import org.jetbrains.compose.resources.Font

@Composable
internal fun ShowcaseScreen(onOpenSettings: () -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentPadding = tabContentPadding(),
        verticalArrangement = Arrangement.spacedBy(SpikeSpacing.sm),
    ) {
        item { TabHeader(title = "Insights", onOpenSettings = onOpenSettings) }
        item { AppearanceControls() }
        item { SectionHeader("Haze blur") }
        item { HazeSample() }
        item { SectionHeader("MaterialShapes") }
        item { ShapesSample() }
        item { SectionHeader("Wavy progress") }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(SpikeSpacing.md)) {
                LinearWavyProgressIndicator(progress = { 0.62f }, modifier = Modifier.fillMaxWidth())
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
        item { SectionHeader("Google Sans Flex axes") }
        item { FlexAxesSample() }
        item { SectionHeader("Arabic") }
        item { ArabicSample() }
        item { SectionHeader("Dynamic Type") }
        item { DynamicTypeSample() }
    }
}

@Composable
private fun HazeSample() {
    val haze = rememberHazeState()
    val style = remember { HazeBlurStyle { blurRadius(20.dp) } }
    val input = remember(haze) { HazeInput.Sources(haze) }
    Box(Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(24.dp))) {
        Column(
            Modifier
                .fillMaxSize()
                .hazeSource(haze)
                .background(Brush.linearGradient(listOf(Color(0xFF1565C0), Color(0xFFF57C00), Color(0xFF0277BD)))),
            verticalArrangement = Arrangement.SpaceEvenly,
        ) {
            repeat(3) {
                Text(
                    "Content behind the blur",
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = SpikeSpacing.md),
                )
            }
        }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(72.dp)
                .hazeBlur(input = input, style = style),
            contentAlignment = Alignment.Center,
        ) {
            Text("Haze panel", color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun ShapesSample() {
    val shapes = listOf(
        MaterialShapes.Cookie4Sided,
        MaterialShapes.Cookie6Sided,
        MaterialShapes.Cookie9Sided,
        MaterialShapes.Cookie12Sided,
        MaterialShapes.Clover4Leaf,
        MaterialShapes.Sunny,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(SpikeSpacing.sm)) {
        shapes.forEach { polygon ->
            Surface(shape = polygon.toShape(), color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp)) {}
        }
    }
}

/** One instance of the variable font at exactly these axes. */
@Composable
private fun flexInstance(weight: Int, roundness: Float, opticalSize: Float, grade: Float): FontFamily {
    val font = Font(
        resource = Res.font.google_sans_flex,
        weight = FontWeight(weight),
        variationSettings = FontVariation.Settings(
            FontVariation.weight(weight),
            FontVariation.Setting("ROND", roundness),
            FontVariation.Setting("opsz", opticalSize),
            FontVariation.Setting("GRAD", grade),
        ),
    )
    return remember(font) { FontFamily(font) }
}

@Composable
private fun FlexAxesSample() {
    val samples = listOf(
        "wght 300" to flexInstance(300, 0f, 18f, 0f),
        "wght 800" to flexInstance(800, 0f, 18f, 0f),
        "ROND 0" to flexInstance(500, 0f, 18f, 0f),
        "ROND 100" to flexInstance(500, 100f, 18f, 0f),
        "opsz 18" to flexInstance(400, 0f, 18f, 0f),
        "opsz 57" to flexInstance(400, 0f, 57f, 0f),
        "GRAD 0" to flexInstance(400, 0f, 18f, 0f),
        "GRAD 100" to flexInstance(400, 0f, 18f, 100f),
    )
    Column(verticalArrangement = Arrangement.spacedBy(SpikeSpacing.xs)) {
        samples.forEach { (label, family) ->
            Text("$label  Spent ₹1,425.50 · Agile 0123", fontFamily = family, fontSize = 24.sp)
        }
        Text("System font  Spent ₹1,425.50 · Agile 0123", fontFamily = FontFamily.Default, fontSize = 24.sp)
    }
}

@Composable
private fun ArabicSample() {
    Column(verticalArrangement = Arrangement.spacedBy(SpikeSpacing.xs)) {
        // Google Sans Flex has no Arabic glyphs: the first line proves the system fallback.
        Text("أنفقت ١٬٤٢٥٫٥٠ ر.س هذا الشهر", style = MaterialTheme.typography.titleLarge)
        Text("مرحبا PennyWise 2026", fontFamily = FontFamily.Default, fontSize = 22.sp)
    }
}

@Composable
private fun DynamicTypeSample() {
    val fontScale = LocalDensity.current.fontScale
    Column(verticalArrangement = Arrangement.spacedBy(SpikeSpacing.xs)) {
        Text("fontScale = $fontScale", style = MaterialTheme.typography.bodyLarge)
        Text("Body text follows the iOS text size setting.", style = MaterialTheme.typography.bodyLarge)
        Text("Label", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun PlanScreen(onOpenSettings: () -> Unit, onAddBudget: () -> Unit) {
    val budgets = listOf(
        Triple("Groceries", 0.42f, "₹4,200.00 of ₹10,000.00"),
        Triple("Dining out", 0.86f, "₹4,300.00 of ₹5,000.00"),
        Triple("Travel (USD)", 0.15f, "$150.00 of $1,000.00"),
    )
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentPadding = tabContentPadding(),
        verticalArrangement = Arrangement.spacedBy(SpikeSpacing.sm),
    ) {
        item { TabHeader(title = "Plan", onOpenSettings = onOpenSettings) }
        item { SectionHeader("Budgets") }
        item {
            GroupedList {
                budgets.forEachIndexed { i, (name, progress, line) ->
                    GroupedRow(position = ListItemPosition.from(i, budgets.size)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpikeSpacing.xs)) {
                            Text(name, style = MaterialTheme.typography.bodyLarge)
                            LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                            Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        item {
            FilledTonalButton(onClick = onAddBudget, modifier = Modifier.padding(top = SpikeSpacing.md)) {
                Text("Open a dialog")
            }
        }
    }
}
