@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.pennywiseai.tracker.ui.components

import android.os.Build
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.effects.BlurredAnimatedVisibility
import com.pennywiseai.tracker.ui.effects.LocalBlurEffects
import dev.chrisbanes.haze.HazeProgressive
import com.pennywiseai.tracker.ui.effects.frostedBlur
import dev.chrisbanes.haze.HazeState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalAnimationApi::class)
@Composable
fun CustomTitleTopAppBar(
    modifier: Modifier = Modifier,
    scrollBehaviorSmall: TopAppBarScrollBehavior,
    scrollBehaviorLarge: TopAppBarScrollBehavior,
    title: String,
    isHomeScreen: Boolean = false,
    hasBackButton: Boolean = false,
    actionContent: @Composable () -> Unit = {},
    titleTrailingContent: @Composable () -> Unit = {},
    navigationContent: @Composable () -> Unit = {},
    extraInfoCard: @Composable () -> Unit = {},
    userName: String = "",
    profileImageUri: String? = null,
    profileBackgroundColor: Int = 0,
    hazeState: HazeState = HazeState(),
    blurEffects: Boolean = LocalBlurEffects.current
) {
    val collapsedFraction = scrollBehaviorLarge.state.collapsedFraction

    // LargeTopAppBar — only when we have a separate large behavior
    if (scrollBehaviorLarge != scrollBehaviorSmall) {
        LargerTopAppBar(
            scrollBehaviorLarge = scrollBehaviorLarge,
            title = title,
            isHomeScreen = isHomeScreen,
            hasBackButton = hasBackButton,
            collapsedFraction = collapsedFraction,
            actionContent = actionContent,
            titleTrailingContent = titleTrailingContent,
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
        isHomeScreen = isHomeScreen,
        hasBackButton = hasBackButton,
        actionContent = actionContent,
        titleTrailingContent = titleTrailingContent,
        navigationContent = navigationContent,
        userName = userName,
        profileImageUri = profileImageUri,
        profileBackgroundColor = profileBackgroundColor,
        collapsedFraction = if (scrollBehaviorLarge != scrollBehaviorSmall) collapsedFraction else 1f,
        modifier = modifier,
        hazeState = hazeState,
        blurEffects = blurEffects
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LargerTopAppBar(
    modifier: Modifier = Modifier,
    scrollBehaviorLarge: TopAppBarScrollBehavior,
    title: String,
    isHomeScreen: Boolean,
    hasBackButton: Boolean = false,
    collapsedFraction: Float,
    extraInfoCard: @Composable () -> Unit = {},
    actionContent: @Composable () -> Unit = {},
    titleTrailingContent: @Composable () -> Unit = {},
    navigationContent: @Composable () -> Unit = {},
    hazeState: HazeState,
    blurEffects: Boolean = true,
    themeColors: ColorScheme,
) {
    LargeTopAppBar(
        title = {
            TitleForLargeTopAppBar(
                title = title,
                titleTrailingContent = titleTrailingContent,
                isHomeScreen = isHomeScreen,
                modifier = modifier,
                extraInfoCard = extraInfoCard,
            )
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent
        ),
        navigationIcon = {
            BlurredAnimatedVisibility(
                visible = hasBackButton && !isHomeScreen,
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut()
            ) {
                navigationContent()
            }
        },
        actions = {
            if (!isHomeScreen) {
                BlurredAnimatedVisibility(
                    visible = true,
                    enter = fadeIn() + scaleIn(),
                    exit = fadeOut() + scaleOut()
                ) {
                    // Lay multiple actions (e.g. Edit + overflow) out horizontally. The
                    // visibility wrapper renders into a Box, not a RowScope, so without
                    // this Row the icons stack on top of each other in the expanded bar.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        actionContent()
                    }
                }
            }
        },
        collapsedHeight = TopAppBarDefaults.LargeAppBarCollapsedHeight,
        expandedHeight = if (isHomeScreen) 150.dp else 110.dp,
        windowInsets = WindowInsets(0.dp),
        scrollBehavior = scrollBehaviorLarge,
        modifier = Modifier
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
            .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.displayCutout))
            .alpha(1f - collapsedFraction)
    )
}

@Composable
private fun TitleForLargeTopAppBar(
    modifier: Modifier = Modifier,
    title: String,
    titleTrailingContent: @Composable () -> Unit = {},
    isHomeScreen: Boolean,
    extraInfoCard: @Composable () -> Unit = {},
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        BlurredAnimatedVisibility(
            visible = !isHomeScreen,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = modifier
                    .fillMaxWidth()
                    .padding(start = Spacing.smd)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineMediumEmphasized,
                    textAlign = TextAlign.Start
                )
                titleTrailingContent()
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
    isHomeScreen: Boolean,
    hasBackButton: Boolean = false,
    actionContent: @Composable () -> Unit = {},
    titleTrailingContent: @Composable () -> Unit = {},
    navigationContent: @Composable () -> Unit = {},
    userName: String = "",
    profileImageUri: String? = null,
    profileBackgroundColor: Int = 0,
    collapsedFraction: Float,
    hazeState: HazeState,
    blurEffects: Boolean = true
) {
    val isVisible = if (isHomeScreen) collapsedFraction > 0.85f else collapsedFraction > 0.01f
    BlurredAnimatedVisibility(
        visible = isVisible,
        enter = fadeIn(),
        exit = fadeOut()
    ) {
        val barColors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent
        )
        val navigationIcon: @Composable () -> Unit = {
            BlurredAnimatedVisibility(
                visible = hasBackButton,
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut()
            ) {
                navigationContent()
            }
        }
        val barModifier = modifier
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
                // The fade relies on the blur to hide what scrolls under it. Without
                // blur (Android 11 and older, or turned off) content showed sharp
                // behind the back button and title, so the bar is opaque there.
                if (blurEffects && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.background,
                            Color.Transparent
                        )
                    )
                } else {
                    SolidColor(MaterialTheme.colorScheme.background)
                }
            )
            .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.displayCutout))
            .alpha(collapsedFraction)

        if (isHomeScreen) {
            // Home's "title" is an avatar next to a name — it belongs at the
            // start, so this one stays a plain (start-aligned) app bar.
            TopAppBar(
                title = {
                    HomeBarTitle(
                        userName = userName,
                        profileImageUri = profileImageUri,
                        profileBackgroundColor = profileBackgroundColor,
                    )
                },
                colors = barColors,
                navigationIcon = navigationIcon,
                actions = {
                    if (collapsedFraction > 0.85f) {
                        actionContent()
                    }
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
            CenterAlignedTopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLarge,
                            textAlign = TextAlign.Center,
                        )
                        titleTrailingContent()
                    }
                },
                colors = barColors,
                navigationIcon = navigationIcon,
                actions = { actionContent() },
                scrollBehavior = scrollBehaviorSmall,
                windowInsets = WindowInsets(0.dp),
                modifier = barModifier
            )
        }
    }
}

/** Home's start-aligned title: app logo plus app title. */
@Composable
private fun HomeBarTitle(
    userName: String = "",
    profileImageUri: String? = null,
    profileBackgroundColor: Int = 0,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(start = Spacing.xs)
    ) {
        Image(
            painter = painterResource(id = R.drawable.share_card_logo),
            contentDescription = com.pennywiseai.tracker.core.Constants.Brand.APP_TAG,
            modifier = Modifier
                .size(Dimensions.Icon.large)
                .clip(CircleShape),
            contentScale = ContentScale.Crop
        )
        Spacer(modifier = Modifier.width(Spacing.smd))
        Text(
            text = com.pennywiseai.tracker.core.Constants.Brand.APP_TAG,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Start,
        )
    }
}
