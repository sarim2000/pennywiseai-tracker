package com.pennywiseai.tracker.ui.theme

import androidx.compose.ui.graphics.Color

// Light Theme Colors - Blue Owl Theme
val md_theme_light_primary = Color(0xFF1565C0)  // Darker blue for better contrast
val md_theme_light_onPrimary = Color(0xFFFFFFFF)  // White on blue - good contrast
val md_theme_light_primaryContainer = Color(0xFFD1E4FF)  // Light blue container
val md_theme_light_onPrimaryContainer = Color(0xFF001D36)  // Very dark blue for text
val md_theme_light_secondary = Color(0xFFF57C00)  // Darker orange for better contrast
val md_theme_light_onSecondary = Color(0xFFFFFFFF)  // White on orange - better than black
val md_theme_light_secondaryContainer = Color(0xFFFFE0B2)  // Light gold
val md_theme_light_onSecondaryContainer = Color(0xFF2C1600)  // Very dark brown for text
val md_theme_light_tertiary = Color(0xFF0277BD)  // Darker cyan blue for contrast
val md_theme_light_onTertiary = Color(0xFFFFFFFF)  // White on tertiary
val md_theme_light_tertiaryContainer = Color(0xFFCAE6FF)  // Light cyan container
val md_theme_light_onTertiaryContainer = Color(0xFF001E30)  // Very dark blue for text
val md_theme_light_error = Color(0xFFBA1A1A)
val md_theme_light_onError = Color(0xFFFFFFFF)
val md_theme_light_errorContainer = Color(0xFFFFDAD6)
val md_theme_light_onErrorContainer = Color(0xFF410002)
val md_theme_light_outline = Color(0xFF79747E)
val md_theme_light_background = Color(0xFFFFFFFF)  // Pure white background
val md_theme_light_onBackground = Color(0xFF1C1B1F)
val md_theme_light_surface = Color(0xFFFAFAFA)  // Very light gray for cards
val md_theme_light_onSurface = Color(0xFF1C1B1F)
val md_theme_light_surfaceVariant = Color(0xFFF5F5F5)  // Light gray for secondary cards
val md_theme_light_onSurfaceVariant = Color(0xFF49454F)
val md_theme_light_surfaceContainerLowest = Color(0xFFFFFFFF)
val md_theme_light_surfaceContainerLow = Color(0xFFFAFAFA)  // Very light gray, almost blending with white background like AMOLED
val md_theme_light_surfaceContainer = Color(0xFFF5F5F5)
val md_theme_light_surfaceContainerHigh = Color(0xFFEEEEF2)
val md_theme_light_surfaceContainerHighest = Color(0xFFE8E8ED)
val md_theme_light_inverseSurface = Color(0xFF313033)
val md_theme_light_inverseOnSurface = Color(0xFFF4EFF4)
val md_theme_light_inversePrimary = Color(0xFF90CAF9)  // Light blue
val md_theme_light_surfaceTint = Color(0xFF1565C0)  // Updated primary blue
val md_theme_light_outlineVariant = Color(0xFFCAC4D0)
val md_theme_light_scrim = Color(0xFF000000)

// Dark Theme Colors - Blue Owl Theme
val md_theme_dark_primary = Color(0xFF90CAF9)  // Light blue for dark mode
val md_theme_dark_onPrimary = Color(0xFF003258)  // Dark blue on light blue
val md_theme_dark_primaryContainer = Color(0xFF1E3A5F)  // Slightly lighter blue container for better contrast
val md_theme_dark_onPrimaryContainer = Color(0xFFD1E4FF)  // Light blue on dark
val md_theme_dark_secondary = Color(0xFFFFB74D)  // Light orange for dark mode
val md_theme_dark_onSecondary = Color(0xFF4A2800)  // Dark brown on orange
val md_theme_dark_secondaryContainer = Color(0xFF5D3200)  // Slightly lighter orange container
val md_theme_dark_onSecondaryContainer = Color(0xFFFFDDB3)  // Light orange on dark
val md_theme_dark_tertiary = Color(0xFF5DD4FC)  // Bright cyan for dark mode
val md_theme_dark_onTertiary = Color(0xFF00344F)  // Dark blue on cyan
val md_theme_dark_tertiaryContainer = Color(0xFF004C6F)  // Dark cyan container
val md_theme_dark_onTertiaryContainer = Color(0xFFCAE6FF)  // Light cyan on dark
val md_theme_dark_error = Color(0xFFFFB4AB)
val md_theme_dark_onError = Color(0xFF690005)
val md_theme_dark_errorContainer = Color(0xFF93000A)
val md_theme_dark_onErrorContainer = Color(0xFFFFDAD6)
val md_theme_dark_outline = Color(0xFF938F99)
val md_theme_dark_background = Color(0xFF000000)  // AMOLED black background
val md_theme_dark_onBackground = Color(0xFFE6E1E5)
val md_theme_dark_surface = Color(0xFF1E1E1E)  // Card surface
val md_theme_dark_onSurface = Color(0xFFE6E1E5)
val md_theme_dark_surfaceVariant = Color(0xFF252525)  // Secondary card surface
val md_theme_dark_onSurfaceVariant = Color(0xFFCAC4D0)
val md_theme_dark_inverseSurface = Color(0xFFE6E1E5)
val md_theme_dark_inverseOnSurface = Color(0xFF313033)
val md_theme_dark_inversePrimary = Color(0xFF1565C0)  // Medium blue
val md_theme_dark_surfaceTint = Color(0xFF90CAF9)  // Light blue
val md_theme_dark_outlineVariant = Color(0xFF49454F)
val md_theme_dark_scrim = Color(0xFF000000)

// Custom Semantic Colors
val success_light = Color(0xFF2E7D32)  // Medium green for good contrast on white
val success_dark = Color(0xFF81C784)  // Lighter green for better contrast on dark backgrounds
val warning_light = Color(0xFFE65100)  // Darker orange for better contrast
val warning_dark = Color(0xFFFFB74D)  // Lighter orange for dark mode

// Transaction Type Colors
// Using distinct colors that work well on both light and dark backgrounds
val income_light = Color(0xFF15803D)  // Green 700 - rich dark green, matching Set as Default button
val income_dark = Color(0xFF4ADE80)   // Green 400 - vibrant true green, readable on dark backgrounds
val expense_light = Color(0xFFBA1A1A) // Error red - matching Clear button, good contrast on white
val expense_dark = Color(0xFFE57373)  // Red 300 - readable on dark backgrounds
val credit_light = Color(0xFFEF6C00)  // Orange 800 for credit card - good on white
val credit_dark = Color(0xFFFFD54F)   // Amber 300 for credit card - readable on dark
val transfer_light = Color(0xFF303F9F) // Indigo 700 for transfers - good on white
val transfer_dark = Color(0xFF9FA8DA)  // Indigo 200 for transfers - readable on dark
val investment_light = Color(0xFF334155) // Slate 700 for investments - high contrast on white
val investment_dark = Color(0xFF90A4AE)  // Blue Grey 300 for investments - readable on dark

// Loan Colors (Amber / Warm)
val loan_light = Color(0xFFFF8F00)           // Amber 800
val loan_dark = Color(0xFFFFCA28)            // Amber 400
val loan_container_light = Color(0xFFFFF8E1) // Amber 50
val loan_container_dark = Color(0xFF3E2723)  // Brown 900

// Category Colors (matching the owl theme)
val category_food = Color(0xFFFF7043)  // Coral
val category_transport = Color(0xFF5C6BC0)  // Indigo
val category_shopping = Color(0xFFAB47BC)  // Purple
val category_bills = Color(0xFF42A5F5)  // Light Blue
val category_entertainment = Color(0xFFEC407A)  // Pink
val category_health = Color(0xFF26A69A)  // Teal
val category_other = Color(0xFF78909C)  // Blue Grey

// Needs & Wants Tag Colors
val tag_needs_dark = Color(0xFFBAE6FD)      // Sky 200 - light cyan/blue with whiteness
val tag_needs_light = Color(0xFF0369A1)     // Sky 700 - rich deep blue
val tag_on_needs_dark = Color(0xFF003258)   // Dark navy blue on light cyan
val tag_on_needs_light = Color(0xFFFFFFFF)  // White on deep blue

val tag_wants_dark = Color(0xFFFEF9C3)      // Yellow 100 - pastel yellow towards white
val tag_wants_light = Color(0xFF9A6B00)     // Dark ochre yellow
val tag_on_wants_dark = Color(0xFF422006)   // Dark warm brown on pastel yellow
val tag_on_wants_light = Color(0xFFFFFFFF)  // White on dark ochre yellow

// Budget Progress Colors
// Green: under 50% spent (safe)
val budget_safe_light = Color(0xFF2E7D32)   // Medium green - good contrast on white
val budget_safe_dark = Color(0xFF81C784)    // Light green - readable on dark

// Yellow/Amber: 50-80% spent (warning)
val budget_warning_light = Color(0xFFFF8F00)  // Amber - good contrast on white
val budget_warning_dark = Color(0xFFFFCA28)   // Light amber - readable on dark

// Red: over 80% spent (danger)
val budget_danger_light = Color(0xFFC62828)   // Red 800 - good contrast on white
val budget_danger_dark = Color(0xFFE57373)    // Red 300 - readable on dark

// Budget Card Colors (for different budget cards)
val budget_card_colors = listOf(
    Color(0xFF1565C0),  // Blue (default)
    Color(0xFF2E7D32),  // Green
    Color(0xFFF57C00),  // Orange
    Color(0xFF7B1FA2),  // Purple
    Color(0xFFD32F2F),  // Red
    Color(0xFF00838F),  // Cyan
    Color(0xFFC2185B),  // Pink
    Color(0xFF455A64)   // Blue Grey
)

// Rose Pine Dawn (Light) - accent palettes
val Dawn_Rose = Color(0xFFD7827E)
val Dawn_Rose_secondary = Color(0xFFD4A373)
val Dawn_Rose_tertiary = Color(0xFFC49B9B)

val Dawn_Iris = Color(0xFF907AA9)
val Dawn_Iris_secondary = Color(0xFF7E9CB9)
val Dawn_Iris_tertiary = Color(0xFFB4637A)

val Dawn_Pine = Color(0xFF286983)
val Dawn_Pine_secondary = Color(0xFF56949F)
val Dawn_Pine_tertiary = Color(0xFF3B8686)

val Dawn_Gold = Color(0xFFEA9D34)
val Dawn_Gold_secondary = Color(0xFFD7827E)
val Dawn_Gold_tertiary = Color(0xFFC4956A)

val Dawn_Love = Color(0xFFB4637A)
val Dawn_Love_secondary = Color(0xFFD7827E)
val Dawn_Love_tertiary = Color(0xFF907AA9)

val Dawn_Foam = Color(0xFF56949F)
val Dawn_Foam_secondary = Color(0xFF286983)
val Dawn_Foam_tertiary = Color(0xFF6E9A6E)

val Dawn_Muted = Color(0xFF797593)
val Dawn_Muted_secondary = Color(0xFF9893A5)
val Dawn_Muted_tertiary = Color(0xFF6E6A86)

val Dawn_Subtle = Color(0xFF908CAA)
val Dawn_Subtle_secondary = Color(0xFF797593)
val Dawn_Subtle_tertiary = Color(0xFFA39FBF)

val Dawn_Text = Color(0xFF575279)
val Dawn_Text_secondary = Color(0xFF6E6A86)
val Dawn_Text_tertiary = Color(0xFF4A4568)

val Dawn_Highlight = Color(0xFFC4A7E7)
val Dawn_Highlight_secondary = Color(0xFF907AA9)
val Dawn_Highlight_tertiary = Color(0xFFB4A0D1)

val Dawn_Surface = Color(0xFF6E6A86)
val Dawn_Surface_secondary = Color(0xFF797593)
val Dawn_Surface_tertiary = Color(0xFF575279)

val Dawn_Overlay = Color(0xFF9893A5)
val Dawn_Overlay_secondary = Color(0xFF908CAA)
val Dawn_Overlay_tertiary = Color(0xFF7E7A96)

// Rose Pine Main (Dark) - accent palettes
val RosePine_Rose = Color(0xFFEBBCBA)
val RosePine_Rose_secondary = Color(0xFFF6C177)
val RosePine_Rose_tertiary = Color(0xFFE0AFA0)

val RosePine_Iris = Color(0xFFC4A7E7)
val RosePine_Iris_secondary = Color(0xFF9CCFD8)
val RosePine_Iris_tertiary = Color(0xFFEB6F92)

val RosePine_Pine = Color(0xFF31748F)
val RosePine_Pine_secondary = Color(0xFF9CCFD8)
val RosePine_Pine_tertiary = Color(0xFF569F9F)

val RosePine_Gold = Color(0xFFF6C177)
val RosePine_Gold_secondary = Color(0xFFEBBCBA)
val RosePine_Gold_tertiary = Color(0xFFE0B08A)

val RosePine_Love = Color(0xFFEB6F92)
val RosePine_Love_secondary = Color(0xFFEBBCBA)
val RosePine_Love_tertiary = Color(0xFFC4A7E7)

val RosePine_Foam = Color(0xFF9CCFD8)
val RosePine_Foam_secondary = Color(0xFF31748F)
val RosePine_Foam_tertiary = Color(0xFF8EC9A0)

val RosePine_Muted = Color(0xFF6E6A86)
val RosePine_Muted_secondary = Color(0xFF908CAA)
val RosePine_Muted_tertiary = Color(0xFF56526E)

val RosePine_Subtle = Color(0xFF908CAA)
val RosePine_Subtle_secondary = Color(0xFF6E6A86)
val RosePine_Subtle_tertiary = Color(0xFFABA6C4)

val RosePine_Text = Color(0xFFE0DEF4)
val RosePine_Text_secondary = Color(0xFF908CAA)
val RosePine_Text_tertiary = Color(0xFFC8C6DD)

val RosePine_Highlight = Color(0xFFC4A7E7)
val RosePine_Highlight_secondary = Color(0xFFEB6F92)
val RosePine_Highlight_tertiary = Color(0xFFB4A0D1)

val RosePine_Surface = Color(0xFF403D52)
val RosePine_Surface_secondary = Color(0xFF524F67)
val RosePine_Surface_tertiary = Color(0xFF2A2837)

val RosePine_Overlay = Color(0xFF524F67)
val RosePine_Overlay_secondary = Color(0xFF6E6A86)
val RosePine_Overlay_tertiary = Color(0xFF403D52)

// Settings Icon Background Colors
val amber_light = Color(0xFFFFF8E1)
val amber_dark = Color(0xFFFF8F00)
val orange_light = Color(0xFFFFF3E0)
val orange_dark = Color(0xFFE65100)
val green_light = Color(0xFFE8F5E9)
val green_dark = Color(0xFF2E7D32)
val teal_light = Color(0xFFE0F2F1)
val teal_dark = Color(0xFF00695C)
val blue_light = Color(0xFFE3F2FD)
val blue_dark = Color(0xFF1565C0)
val indigo_light = Color(0xFFE8EAF6)
val indigo_dark = Color(0xFF283593)
val red_light = Color(0xFFFFEBEE)
val red_dark = Color(0xFFC62828)
val pink_light = Color(0xFFFCE4EC)
val pink_dark = Color(0xFFAD1457)
val purple_light = Color(0xFFF3E5F5)
val purple_dark = Color(0xFF6A1B9A)
val cyan_light = Color(0xFFE0F7FA)
val cyan_dark = Color(0xFF00838F)
val yellow_light = Color(0xFFFFF8E1)
val yellow_dark = Color(0xFFF57F17)
/** Body text on a [yellow_light] surface — readable in both themes since the surface never darkens. */
val yellow_on_light = Color(0xFF3A2B00)
/** Pro tonal card in dark theme: a deep gold surface so it sits with the other cards. */
val yellow_surface_dark = Color(0xFF2E2614)
/** Text on [yellow_surface_dark]. */
val yellow_on_dark = Color(0xFFFFE6A8)
/** Accent (icon, action) on [yellow_surface_dark]. */
val yellow_accent_dark = Color(0xFFFFC24A)
val grey_light = Color(0xFFECEFF1)
val grey_dark = Color(0xFF546E7A)

// AMOLED Dark Mode Colors
val amoled_background = Color(0xFF000000)
val amoled_surface = Color(0xFF1A1A1A)
val amoled_surfaceVariant = Color(0xFF242424)
val amoled_surfaceContainerLowest = Color(0xFF000000)
val amoled_surfaceContainerLow = Color(0xFF141414)
val amoled_surfaceContainer = Color(0xFF1C1C1C)
val amoled_surfaceContainerHigh = Color(0xFF272727)
val amoled_surfaceContainerHighest = Color(0xFF323232)
val amoled_surfaceBright = Color(0xFF2A2A2A)
val amoled_surfaceDim = Color(0xFF0A0A0A)
