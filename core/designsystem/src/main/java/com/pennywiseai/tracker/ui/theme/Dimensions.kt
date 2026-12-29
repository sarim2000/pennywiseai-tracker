package com.pennywiseai.tracker.ui.theme

import androidx.compose.ui.unit.dp

/**
 * Semantic dimensions layered on top of the raw [Spacing] scale.
 *
 * Rule of thumb: reach for a token here when the value has a *meaning*
 * ("standard icon", "card padding", "minimum touch target"). Reach for
 * [Spacing] when you just need a gap. Never hard-code a dp literal in a screen
 * — if nothing here fits, add a token so the next screen agrees with this one.
 */
object Dimensions {

    // ── Padding ───────────────────────────────────────────────────────────
    object Padding {
        /** Screen gutter — content inset from the window edge. */
        val content = Spacing.Layout.screenHorizontal

        /** Card internal padding. Matches [content] so a card's text lines up
         *  with unwrapped text on the same screen. */
        val card = 16.dp

        /** Denser card padding for list rows and compact tiles. */
        val cardCompact = 12.dp

        /** Vertical padding for a two-line list row (with 16dp horizontal). */
        val listRowVertical = 12.dp

        /** Dialog / bottom-sheet content padding (Material 3 spec). */
        val dialog = 24.dp

        /** Empty-state block padding. */
        val empty = 32.dp

        /** FAB inset from the screen edge. */
        val fab = 16.dp
    }

    // ── Elevation ─────────────────────────────────────────────────────────
    // The app is predominantly flat: containers are separated by tonal
    // surfaces (surfaceContainerLow/High) rather than shadows. Only genuinely
    // floating things get elevation.
    object Elevation {
        val none = 0.dp
        val card = 0.dp
        val raisedCard = 1.dp
        val bottomBar = 3.dp
        val fab = 6.dp
        val dialog = 8.dp
    }

    // ── Alpha ─────────────────────────────────────────────────────────────
    // Only ever apply these to a *strong* colour role (onSurface, onPrimary…).
    // Dimming an already-muted role such as onSurfaceVariant stacks two
    // reductions and drops below the WCAG AA contrast floor.
    object Alpha {
        const val high = 0.90f
        const val medium = 0.55f
        const val disabled = 0.38f
        const val divider = 0.12f
        const val surface = 0.65f

        /** Placeholder / skeleton content shown behind an empty state. */
        const val ghost = 0.12f

        /** A category colour washed behind its own glyph (transaction rows, detail badge). */
        const val categoryTint = 0.14f

        /**
         * A meter's track moved off its token, as a wash of ink on the card: visible on the card,
         * yet near enough to its tone to keep the meter's colour readable (MeterContrastTest).
         */
        const val meterTrack = 0.3f
    }

    // ── Icon sizes ────────────────────────────────────────────────────────
    // Five steps, each with a clear job. Anything outside this set reads as a
    // mistake next to its neighbours.
    object Icon {
        /** Dots, legend swatches, trend arrows glued to text. */
        val tiny = 12.dp

        /** Inline with body text — trailing chevrons in buttons, chip icons. */
        val small = 16.dp

        /** Inline with a title, dense toolbars, list-row trailing affordances. */
        val inline = 20.dp

        /** The default: app-bar actions, list leading icons, standard buttons. */
        val medium = 24.dp

        /** Icon inside a tonal circle, or a prominent standalone glyph. */
        val large = 32.dp

        /** Leading avatar / brand-logo circle in a list row (M3 standard). */
        val list = 40.dp

        /** Alias of [list] for non-list avatars (settings rows, headers). */
        val avatar = 40.dp

        /** Larger avatar — profile headers, prominent settings rows. */
        val avatarLarge = 48.dp

        /** The merchant avatar heading a detail screen (transaction detail). */
        val hero = 56.dp

        /** The category badge heading the transaction detail screen, and its glyph. */
        val detailBadge = 92.dp
        val detailBadgeGlyph = 44.dp

        /** The category badge at the bottom end of a merchant logo in a list row, and its glyph. */
        val cornerBadge = 20.dp
        val cornerBadgeGlyph = 12.dp

        /** The same badge on the transaction detail screen's [detailBadge], and its glyph. */
        val detailCornerBadge = 32.dp
        val detailCornerBadgeGlyph = 20.dp

        /** The glyph inside an empty-state circle. */
        val emptyStateGlyph = 32.dp

        /** The empty-state circle itself. */
        val emptyStateContainer = 64.dp

        /** Full-bleed illustrative icon for a whole-screen empty state. */
        val extraLarge = 96.dp
    }

    // ── Corner radius ─────────────────────────────────────────────────────
    // Mirrors MaterialTheme.shapes; use the theme shapes where a Shape is
    // accepted and these only where a raw Dp is needed.
    object CornerRadius {
        /** Interior corners of a row inside a connected/grouped list block. */
        val small = 4.dp
        val medium = 8.dp
        val card = 12.dp
        val large = 16.dp
        val extraLarge = 28.dp

        /** For circular elements. */
        val full = 50.dp
    }

    // ── Component metrics ─────────────────────────────────────────────────
    object Component {
        val bottomBarHeight = 80.dp

        /** Expanded height of `CustomTitleTopAppBar`'s collapsing bar (title only). */
        val appBarExpandedHeight = 110.dp

        /** The same bar with a subtitle line — one M3 subtitle step (24dp) taller. */
        val appBarExpandedHeightWithSubtitle = 134.dp

        /** Top row of a tab root's expanded bar: no back button, so just an inset above the title. */
        val appBarTabTopRow = 16.dp

        /** Home's expanded bar, tall enough to hold the GreetingCard. */
        val homeAppBarExpandedHeight = 158.dp

        /** The year review's month bars. */
        val reviewBarHeight = 72.dp

        /** Width of a theme preview card in Appearance (Mihon's 9:16 mini-app mock-up). */
        val themePreviewWidth = 114.dp

        /** Widest a current value may get at the end of a settings row. */
        val rowValueMaxWidth = 96.dp

        /** The shaped tile of a Home shortcut (Budgets, Bills, Accounts…). */
        val shortcutTile = 64.dp

        /** Height of a status pill such as Home's "Updated 5 min ago". */
        val statusChipHeight = 32.dp

        /** The Pro "membership ring" edging Home's avatar. */
        val avatarRingWidth = 2.dp

        /** The outline around a selected chart mark, such as a heatmap day. */
        val chartSelectionRing = 2.dp

        /** A line chart's series stroke, a plotted point's dot and the selected point's larger dot. */
        val chartLineWidth = 2.dp
        val chartPointRadius = 3.dp
        val chartSelectedPointRadius = 5.dp

        /** Line charts: Analytics' trend, and an account's balance inside its card. */
        val trendChartHeight = 220.dp
        val balanceChartHeight = 180.dp

        /** Outline of an upcoming step dot in onboarding's progress row. */
        val stepDotRingWidth = 1.5.dp

        /** Height of the floating nav pill, and the side of the action docked beside it. */
        val floatingNavHeight = 64.dp

        /** The selected-tab indicator inside the floating nav pill. */
        val floatingNavIndicatorHeight = 48.dp
        val floatingNavIndicatorWidth = 64.dp

        /** Gap between the floating nav pill and the system navigation bar. */
        val floatingNavBottomGap = 12.dp

        /** Corner of the squircle action docked beside the floating nav pill. */
        val dockedActionCornerRadius = 20.dp
        /** Corner while the docked action is held — the M3 Expressive press morph. */
        val dockedActionPressedCornerRadius = 12.dp

        /** The docked action when it stacks above Ask's squircle: smaller, so the owl leads. */
        val dockedActionSmallSize = 48.dp
        val dockedActionSmallCornerRadius = 16.dp

        /** The owl inside Ask's squircle: large enough to draw in full (past [Icon.large]). */
        val chatDockMascot = 52.dp

        val buttonHeight = 48.dp

        /** Accessibility floor for anything tappable. */
        val minTouchTarget = 48.dp

        /** Compact icon-button footprint — still tappable, visually lighter.
         *  Pair with a 48dp touch target via `minimumInteractiveComponentSize`
         *  or generous surrounding padding. */
        val iconButton = 40.dp

        /** Minimum height of a single-line list row. */
        val listItemMinHeight = 56.dp

        val dividerThickness = 1.dp

        /** Divider between the stat blocks of a summary card (Analytics). */
        val dividerThicknessEmphasis = 1.5.dp

        /** Hairline used to outline cards in dark mode. */
        val hairline = 0.5.dp

        val progressIndicatorSize = 24.dp
        val chipHeight = 32.dp
        /** A long profile name beside an account's is cut here, so the account keeps most of the line. */
        val profileTagMaxWidth = 96.dp

        /**
         * Height of a determinate progress track (budget spend, loan repayment,
         * download). Budget bars were 10dp, loan bars 6dp and download bars the
         * Material default — three weights for the same idea.
         */
        val progressBarHeight = 8.dp

        /** `WavyMeter`: no stop dot and no travel (a still wave), and the calmer wavelength for dense list rows. */
        val wavyMeterStop = 0.dp
        val wavyMeterDenseWavelength = 24.dp

        /** The "today" tick on a budget meter: stands a little proud of the track so it reads over the fill. */
        val paceTickHeight = 14.dp
        val paceTickWidth = 2.dp

        /** Goal progress ring on a card, and its stroke (#914). */
        val goalRing = 56.dp
        val goalRingStroke = 6.dp

        /** A 25 / 50 / 75% milestone dot on the goal ring: a third of its stroke across. */
        val goalRingMilestoneDot = 2.dp

        /** A goal ring in a list row (the Add to goal picker), and its stroke. */
        val goalRingSmall = 40.dp
        val goalRingSmallStroke = 4.dp

        /** The big goal ring on a roomy goal widget, and its stroke. */
        val goalRingLarge = 168.dp
        val goalRingLargeStroke = 12.dp

        /** Insights hero: the period-history chart, its widest bar and its shortest non-zero bar. */
        val insightsChartHeight = 160.dp
        val insightsBarMaxWidth = 32.dp
        val insightsBarMinHeight = 12.dp

        /** One bar of a pair in the Insights income-and-spending chart: two fit a slot with air between pairs. */
        val insightsPairedBarWidth = 14.dp

        /** The "Where it went" donut and its ring; the hole fits a selected slice's readout. */
        val insightsDonut = 200.dp
        val insightsDonutRing = 12.dp

        /** One column of a spreadsheet preview (statement import's column mapping, #13). */
        val tableCellWidth = 112.dp

        /** The colour dot beside a chart legend entry. */
        val legendDot = 10.dp

        /** The dot under a calendar day that has a payment due. */
        val calendarDot = 6.dp

        /** Tallest a scrolling list inside a dialog grows (Track Other Apps, #994). */
        val dialogListMaxHeight = 360.dp

        /** Standard FAB diameter. */
        val fab = 56.dp

        /** How far a FAB stack sits above the system bar inset, clearing the nav bar. */
        val fabBottomInset = 96.dp

        /**
         * Extra bottom padding a scrolling list needs so its last row can be
         * scrolled clear of a FAB stack. Add to [bottomBarHeight] on screens
         * that also have a bottom nav bar.
         */
        val fabScrollClearance = 112.dp

        /** The owl heading the empty Ask chat and its model screens. */
        val chatHeroMascot = 112.dp

        val budgetPaceChartHeight = 120.dp

        /** A tile in the category icon picker grid (its glyph is [Icon.medium]). */
        val iconPickerTile = 56.dp

        /** Narrowest column of that grid: the tile plus room for its two-line label. */
        val iconPickerCell = 64.dp
    }
}
