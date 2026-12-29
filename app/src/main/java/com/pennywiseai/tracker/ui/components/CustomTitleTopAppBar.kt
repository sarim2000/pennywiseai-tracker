package com.pennywiseai.tracker.ui.components

import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.animations.pwFadeIn
import com.pennywiseai.tracker.ui.animations.pwFadeOut
import com.pennywiseai.tracker.ui.animations.rememberAnimationsEnabled
import com.pennywiseai.tracker.ui.effects.BlurredAnimatedVisibility
import com.pennywiseai.tracker.ui.effects.LocalBlurEffects
import com.pennywiseai.tracker.ui.effects.frostedBlur
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.GoogleSansFlexAxes
import com.pennywiseai.tracker.ui.theme.LocalGoogleSansFlexActive
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.withFlexAxes
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalAnimationApi::class)
@Composable
fun CustomTitleTopAppBar(
    modifier: Modifier = Modifier,
    scrollBehaviorSmall: TopAppBarScrollBehavior,
    scrollBehaviorLarge: TopAppBarScrollBehavior,
    title: String,
    subtitle: String? = null,
    /** Small line above the expanded title ("November" over "Activity"). */
    overline: String? = null,
    isHomeScreen: Boolean = false,
    hasBackButton: Boolean = false,
    actionContent: @Composable () -> Unit = {},
    navigationContent: @Composable () -> Unit = {},
    extraInfoCard: @Composable () -> Unit = {},
    userName: String = "",
    profileImageUri: String? = null,
    profileBackgroundColor: Int = 0,
    isPro: Boolean = false,
    /** Home only: tapping the collapsed avatar and name (opens Settings). */
    onProfileClick: (() -> Unit)? = null,
    hazeState: HazeState = HazeState(),
    blurEffects: Boolean = LocalBlurEffects.current,
    /** [RevealAmountsAction] first in the actions. Home puts its own in its actions. */
    revealAmountsAction: Boolean = !isHomeScreen,
) {
    // Read in the draw phase (graphicsLayer), not here: a composition read would recompose
    // both bars on every scroll frame.
    val collapsedFraction: () -> Float = remember(scrollBehaviorLarge) { { scrollBehaviorLarge.state.collapsedFraction } }
    val actions: @Composable () -> Unit = {
        if (revealAmountsAction) RevealAmountsAction()
        actionContent()
    }

    // Scrolling a list from code doesn't reach the header, so it opens by itself.
    // Effects spec: a spatial spring would overshoot into the fully open clamp.
    val open = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    OnTabReselect {
        val bar = scrollBehaviorLarge.state
        bar.contentOffset = 0f
        // Stops once a drag moves the header: the finger wins.
        var written = bar.heightOffset
        animate(written, 0f, animationSpec = open) { value, _ ->
            if (bar.heightOffset == written) {
                bar.heightOffset = value
                written = bar.heightOffset
            }
        }
    }

    // LargeTopAppBar — only when we have a separate large behavior
    if (scrollBehaviorLarge != scrollBehaviorSmall) {
        LargerTopAppBar(
            scrollBehaviorLarge = scrollBehaviorLarge,
            title = title,
            subtitle = subtitle,
            overline = overline,
            isHomeScreen = isHomeScreen,
            hasBackButton = hasBackButton,
            collapsedFraction = collapsedFraction,
            actionContent = actions,
            navigationContent = navigationContent,
            extraInfoCard = extraInfoCard,
            hazeState = hazeState,
            blurEffects = blurEffects,
            themeColors = MaterialTheme.colorScheme
        )
    }

    // Regular TopAppBar — fades in as LargeTopAppBar collapses
    RegularTopAppBar(
        scrollBehaviorSmall = scrollBehaviorSmall,
        title = title,
        subtitle = subtitle,
        isHomeScreen = isHomeScreen,
        hasBackButton = hasBackButton,
        actionContent = actions,
        navigationContent = navigationContent,
        userName = userName,
        profileImageUri = profileImageUri,
        profileBackgroundColor = profileBackgroundColor,
        isPro = isPro,
        onProfileClick = onProfileClick,
        collapsedFraction = if (scrollBehaviorLarge != scrollBehaviorSmall) collapsedFraction else FullyCollapsed,
        // A bar that never expands has nothing to morph from: plain titleLarge.
        morphState = if (scrollBehaviorLarge != scrollBehaviorSmall) scrollBehaviorLarge.state else null,
        modifier = modifier,
    )
}

/** The regular bar's fraction when there is no separate large bar to hand over from. */
private val FullyCollapsed: () -> Float = { 1f }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LargerTopAppBar(
    modifier: Modifier = Modifier,
    scrollBehaviorLarge: TopAppBarScrollBehavior,
    title: String,
    subtitle: String?,
    overline: String?,
    isHomeScreen: Boolean,
    hasBackButton: Boolean = false,
    collapsedFraction: () -> Float,
    extraInfoCard: @Composable () -> Unit = {},
    actionContent: @Composable () -> Unit = {},
    navigationContent: @Composable () -> Unit = {},
    hazeState: HazeState,
    blurEffects: Boolean = true,
    themeColors: ColorScheme,
) {
    // The M3 Expressive flexible bar. Without a subtitle it lays out exactly
    // like the LargeTopAppBar it replaced (same internals and title padding);
    // our title sets its own emphasized style, so the bar's default type
    // doesn't apply.
    val barModifier = Modifier
        .fillMaxWidth()
        .then(
            if (blurEffects) Modifier.frostedBlur(
                hazeState,
                blurRadius = 10.dp,
                edgeTreatment = BlurredEdgeTreatment.Rectangle,
                progressive = HazeProgressive.verticalGradient(startIntensity = 1f, endIntensity = 0f),
            ) else Modifier
        )
        .background(
            Brush.verticalGradient(
                colors = listOf(
                    themeColors.background,
                    Color.Transparent
                )
            )
        )
        .windowInsetsPadding(WindowInsets.statusBars)
        .graphicsLayer {
            // Modifier.alpha's layer: clips only while translucent.
            val a = 1f - collapsedFraction()
            alpha = a
            clip = a != 1f
        }

    if (!hasBackButton) {
        // A tab root has nothing for the M3 bar's fixed 64dp top row (no back button), so it
        // gets its own header: title row right under the status bar, actions and avatar on
        // that row, as in the redesign mock.
        TabRootHeader(scrollBehavior = scrollBehaviorLarge, modifier = barModifier) {
            TitleForLargeTopAppBar(
                title = title,
                overline = overline,
                trailing = actionContent,
                isHomeScreen = isHomeScreen,
                morphState = scrollBehaviorLarge.state,
                // The bar's 4dp inset, so the title and the avatar both sit on the 16dp content
                // margin. Home's greeting (extraInfoCard) brings its own content padding.
                modifier = modifier.padding(horizontal = Spacing.xs),
                titleAlpha = { CollapsingTitleFade.expanded(collapsedFraction()) },
                extraInfoCard = extraInfoCard,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(start = Dimensions.Padding.content)
                        .graphicsLayer { alpha = CollapsingTitleFade.expanded(collapsedFraction()) }
                )
            }
        }
        return
    }

    LargeFlexibleTopAppBar(
        title = {
            TitleForLargeTopAppBar(
                title = title,
                overline = overline,
                isHomeScreen = isHomeScreen,
                morphState = scrollBehaviorLarge.state,
                titleMaxLines = 2,
                modifier = modifier,
                // M3 also draws this slot in the bar's collapsed top row (fading in late), still
                // in our large style: a ghost behind the regular bar's centred title. Fading the
                // large title out early hides that copy as well.
                titleAlpha = { CollapsingTitleFade.expanded(collapsedFraction()) },
                extraInfoCard = extraInfoCard,
            )
        },
        subtitle = subtitle?.let {
            {
                Text(
                    text = it,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // Lines up with the title's start inset.
                    modifier = Modifier
                        .padding(start = Spacing.smd)
                        .graphicsLayer { alpha = CollapsingTitleFade.expanded(collapsedFraction()) }
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent
        ),
        navigationIcon = {
            BlurredAnimatedVisibility(
                visible = hasBackButton && !isHomeScreen,
                enter = pwFadeIn(),
                exit = pwFadeOut()
            ) {
                navigationContent()
            }
        },
        actions = {
            BlurredAnimatedVisibility(
                visible = !isHomeScreen,
                enter = pwFadeIn(),
                exit = pwFadeOut()
            ) {
                // Lay multiple actions (e.g. Edit + overflow) out horizontally. The
                // visibility wrapper renders into a Box, not a RowScope, so without
                // this Row the icons stack on top of each other in the expanded bar.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    actionContent()
                }
            }
        },
        collapsedHeight = TopAppBarDefaults.LargeAppBarCollapsedHeight,
        expandedHeight = when {
            isHomeScreen -> Dimensions.Component.homeAppBarExpandedHeight
            subtitle != null || overline != null -> Dimensions.Component.appBarExpandedHeightWithSubtitle
            else -> Dimensions.Component.appBarExpandedHeight
        },
        windowInsets = WindowInsets(0.dp),
        scrollBehavior = scrollBehaviorLarge,
        modifier = barModifier,
    )
}

/**
 * A tab root's expanded header. It collapses with [scrollBehavior] like the M3 bar does
 * (height shrinks by the scrolled offset, content slides up under the clip), so the regular
 * bar still fades in on top once it's gone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TabRootHeader(
    scrollBehavior: TopAppBarScrollBehavior,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = scrollBehavior.state
    Column(
        modifier = modifier
            .clipToBounds()
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                val limit = -placeable.height.toFloat()
                if (state.heightOffsetLimit != limit) state.heightOffsetLimit = limit
                val height = (placeable.height + state.heightOffset).roundToInt().coerceAtLeast(0)
                layout(placeable.width, height) { placeable.place(0, height - placeable.height) }
            }
            .padding(top = Dimensions.Component.appBarTabTopRow, bottom = Spacing.md),
    ) {
        // The M3 bar provides this for its slots; without it titles and action icons
        // fall back to black, unreadable in dark theme.
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            content()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TitleForLargeTopAppBar(
    modifier: Modifier = Modifier,
    title: String,
    overline: String? = null,
    trailing: @Composable () -> Unit = {},
    isHomeScreen: Boolean,
    morphState: TopAppBarState,
    titleMaxLines: Int = 1,
    titleAlpha: () -> Float = { 1f },
    extraInfoCard: @Composable () -> Unit = {},
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        BlurredAnimatedVisibility(
            visible = !isHomeScreen,
            enter = pwFadeIn(),
            exit = pwFadeOut()
        ) {
            // Overline + big bold title, with a tab's avatar (Settings) on the same row.
            Row(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(start = Spacing.smd),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .graphicsLayer { alpha = titleAlpha() }
                ) {
                    if (overline != null) {
                        Text(
                            text = overline,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = title,
                        style = collapsingTitleStyle(MaterialTheme.typography.headlineLargeEmphasized, morphState, restStep = 0),
                        textAlign = TextAlign.Start,
                        maxLines = titleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // Action icons take the M3 bar's onSurfaceVariant, as Home's header icons do.
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) { trailing() }
                TabProfileButton()
            }
        }
        extraInfoCard()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RegularTopAppBar(
    modifier: Modifier = Modifier,
    scrollBehaviorSmall: TopAppBarScrollBehavior,
    title: String,
    subtitle: String?,
    isHomeScreen: Boolean,
    hasBackButton: Boolean = false,
    actionContent: @Composable () -> Unit = {},
    navigationContent: @Composable () -> Unit = {},
    userName: String = "",
    profileImageUri: String? = null,
    profileBackgroundColor: Int = 0,
    isPro: Boolean = false,
    /** Home only: tapping the collapsed avatar and name (opens Settings). */
    onProfileClick: (() -> Unit)? = null,
    collapsedFraction: () -> Float,
    morphState: TopAppBarState?,
) {
    // Recomposes only when the bar crosses the threshold, not on every scroll frame.
    val visible by remember(collapsedFraction) { derivedStateOf { collapsedFraction() > 0.01f } }
    BlurredAnimatedVisibility(
        visible = visible,
        enter = pwFadeIn(),
        exit = pwFadeOut()
    ) {
        val barColors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent
        )
        val navigationIcon: @Composable () -> Unit = {
            BlurredAnimatedVisibility(
                visible = hasBackButton,
                enter = pwFadeIn(),
                exit = pwFadeOut()
            ) {
                navigationContent()
            }
        }
        val barModifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                val a = collapsedFraction()
                alpha = a
                clip = a != 1f
            }
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.statusBars)

        if (isHomeScreen) {
            // Home's "title" is an avatar next to a name — it belongs at the
            // start, so this one stays a plain (start-aligned) app bar.
            TopAppBar(
                title = {
                    HomeBarTitle(
                        userName = userName,
                        profileImageUri = profileImageUri,
                        profileBackgroundColor = profileBackgroundColor,
                        isPro = isPro,
                        onClick = onProfileClick,
                    )
                },
                colors = barColors,
                navigationIcon = navigationIcon,
                actions = {
                    actionContent()
                    TabProfileButton()
                },
                scrollBehavior = scrollBehaviorSmall,
                windowInsets = WindowInsets(0.dp),
                modifier = barModifier
            )
        } else {
            // CenterAlignedTopAppBar centres against the *bar*, not against
            // whatever is left over beside the navigation icon. This used to
            // be a hand-rolled -26dp nudge applied only when the caller
            // claimed to have no action button — so the nine screens that
            // claimed an action button while rendering none ended up with the
            // title visibly off to the right.
            // Shows only once the large title has faded out, so the two never overlap.
            val titleModifier = Modifier.graphicsLayer { alpha = CollapsingTitleFade.collapsed(collapsedFraction()) }
            val barTitle: @Composable () -> Unit = {
                Text(
                    text = title,
                    style = collapsingTitleStyle(MaterialTheme.typography.titleLarge, morphState, restStep = TitleMorph.STEPS),
                    textAlign = TextAlign.Center,
                    modifier = titleModifier,
                )
            }
            if (subtitle == null) {
                CenterAlignedTopAppBar(
                    title = barTitle,
                    colors = barColors,
                    navigationIcon = navigationIcon,
                    actions = {
                        actionContent()
                        TabProfileButton()
                    },
                    scrollBehavior = scrollBehaviorSmall,
                    windowInsets = WindowInsets(0.dp),
                    modifier = barModifier
                )
            } else {
                // Same centred layout (both share M3's single-row bar), plus
                // the subtitle line under the title.
                TopAppBar(
                    title = barTitle,
                    subtitle = {
                        Text(text = subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = titleModifier)
                    },
                    titleHorizontalAlignment = Alignment.CenterHorizontally,
                    colors = barColors,
                    navigationIcon = navigationIcon,
                    actions = {
                        actionContent()
                        TabProfileButton()
                    },
                    scrollBehavior = scrollBehaviorSmall,
                    windowInsets = WindowInsets(0.dp),
                    modifier = barModifier
                )
            }
        }
    }
}

/**
 * How the large and the collapsed title hand over while the bar collapses. The two bars are
 * stacked and already fade as a whole (`1 - f` and `f`); with only that, both titles sit at
 * mid opacity in the same band mid-collapse and read as a doubled title. On top of it, the
 * large title is gone by [HANDOFF] and the collapsed one starts there — a fade-through, so
 * at most one title is ever visible. The bars' chrome (back arrow, actions) keeps its fade.
 */
internal object CollapsingTitleFade {
    const val HANDOFF = 0.5f

    /** Extra alpha for the large title at [collapsedFraction]: 1 when expanded, 0 from [HANDOFF]. */
    fun expanded(collapsedFraction: Float): Float = (1f - collapsedFraction / HANDOFF).coerceIn(0f, 1f)

    /** Extra alpha for the collapsed bar's title: 0 up to [HANDOFF], 1 when collapsed. */
    fun collapsed(collapsedFraction: Float): Float = ((collapsedFraction - HANDOFF) / (1f - HANDOFF)).coerceIn(0f, 1f)
}

/**
 * How the bar title's Google Sans Flex axes move as the bar collapses. The
 * expanded and collapsed titles are two texts crossfading, and both take the
 * same axes at every point, so the handover reads as one title changing shape.
 *
 * Expanded is the Expressive heading: `ROND` 100 at the expanded title's
 * optical size. Collapsed tightens to `ROND` 40 at the bar title's optical
 * size: crisper in the dense 64dp row beside the icons, while keeping some of
 * the heading's softness (`ROND` 0 is the body cut and would read as copy).
 */
internal object TitleMorph {
    /** `ROND` 100 → 40 in `ROUNDNESS_STEP`s: every step is a distinct, cached variant. */
    const val STEPS = 6
    const val EXPANDED_ROUNDNESS = GoogleSansFlexAxes.HEADING_ROUNDNESS
    const val COLLAPSED_ROUNDNESS = 40f

    /** The step for [collapsedFraction]: 0 expanded … [STEPS] collapsed. */
    fun step(collapsedFraction: Float): Int = (collapsedFraction.coerceIn(0f, 1f) * STEPS).roundToInt()
}

/**
 * This title style at [step] of the morph. `opsz` runs from [expandedSize] to
 * [collapsedSize]; it changes advance widths by under 1% over that range, so
 * the start-aligned expanded title's end and the centred bar title's edges
 * move by a dp or so in total, over three steps — not visible as jitter.
 * `ROND` never changes widths.
 */
internal fun TextStyle.morphedTitle(step: Int, expandedSize: TextUnit, collapsedSize: TextUnit): TextStyle {
    val t = step.toFloat() / TitleMorph.STEPS
    return withFlexAxes(
        roundness = TitleMorph.EXPANDED_ROUNDNESS + (TitleMorph.COLLAPSED_ROUNDNESS - TitleMorph.EXPANDED_ROUNDNESS) * t,
        opticalSize = expandedSize.value + (collapsedSize.value - expandedSize.value) * t,
    )
}

/**
 * [base] (a theme style) morphed to [state]'s point along the collapse, or
 * [base] itself without Google Sans Flex. The fraction is read through the
 * quantized step, so the title recomposes a few times per collapse rather than
 * on every scrolled pixel.
 *
 * Without a collapsing bar ([state] null), or under reduced motion, nothing
 * morphs: each title holds the style it rests at with animations on,
 * [restStep] (0 for the expanded title, [TitleMorph.STEPS] for the bar title),
 * so every bar title looks the same at rest, collapsing or fixed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun collapsingTitleStyle(base: TextStyle, state: TopAppBarState?, restStep: Int): TextStyle {
    if (!LocalGoogleSansFlexActive.current) return base
    val animate = rememberAnimationsEnabled()
    val step by remember(state, animate) {
        derivedStateOf { if (state != null && animate) TitleMorph.step(state.collapsedFraction) else restStep }
    }
    val typography = MaterialTheme.typography
    return base.morphedTitle(step, typography.headlineLargeEmphasized.fontSize, typography.titleLarge.fontSize)
}

/**
 * The title style of a bar that never expands (a plain M3 `TopAppBar`): the
 * cut a collapsed [CustomTitleTopAppBar] title rests at, so fixed and
 * collapsing bars match.
 */
@Composable
internal fun barTitleStyle(): TextStyle = collapsingTitleStyle(MaterialTheme.typography.titleLarge, state = null, restStep = TitleMorph.STEPS)

/** Home's start-aligned title: avatar plus the user's name. */
@Composable
private fun HomeBarTitle(
    userName: String,
    profileImageUri: String?,
    profileBackgroundColor: Int,
    isPro: Boolean,
    onClick: (() -> Unit)?,
) {
    val settingsLabel = androidx.compose.ui.res.stringResource(R.string.settings_title)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .then(if (onClick != null) Modifier.clickable(onClickLabel = settingsLabel, role = Role.Button, onClick = onClick) else Modifier)
            .padding(start = Spacing.xs)
    ) {
        // The shared avatar, so a photo that won't load shows initials here too.
        ProfileAvatar(
            name = userName,
            imageUri = profileImageUri,
            backgroundColor = profileBackgroundColor,
            size = Dimensions.Icon.large,
            shape = CircleShape,
            initialsStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            isPro = isPro,
        )
        Spacer(modifier = Modifier.width(Spacing.smd))
        Text(
            text = userName.ifBlank { "PennyWise" },
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Start,
        )
    }
}
