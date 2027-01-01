# PennyWise Design System

Material 3 (Expressive), with a small set of app-specific tokens and components
layered on top. This document describes what is **actually implemented** — if
the code and this file disagree, the code in `core/designsystem/src/main/java/com/pennywiseai/tracker/ui/theme/`
is the source of truth and this file is the bug.

## The one rule

**Never hard-code a dp or sp value in a screen.** Every spacing, size and text
style comes from a token. If nothing fits, add a token — then the next screen
agrees with this one instead of inventing a fourth value for the same idea.

The tokens live in four files:

| File | Holds |
|---|---|
| `theme/Spacing.kt` | The raw 4dp scale + `Spacing.Layout.*` semantic gaps |
| `theme/Dimensions.kt` | Semantic sizes: padding, icons, elevation, component metrics |
| `theme/Type.kt` | The Material type scale (tuned — see below) |
| `theme/TextStyles.kt` | `PennyWiseText.*` — money, row, chart and label styles |

---

## Spacing

### The scale (`Spacing`)

| Token | Value | Use |
|---|---|---|
| `xxs` | 2dp | Hairline separation; grouped-list gutter; stacked meta lines |
| `xs` | 4dp | Tight pairing — a label above its value |
| `sm` | 8dp | Related items inside one block |
| `smd` | 12dp | Between `sm` and `md` — icon-to-label in a row, compact gaps |
| `md` | 16dp | The workhorse: card padding, screen gutters, list gaps |
| `lg` | 24dp | Between distinct blocks inside a section |
| `xl` | 32dp | Between sections |
| `xxl` / `xxxl` | 48 / 64dp | Large vertical breaks |

### Semantic gaps (`Spacing.Layout`)

Prefer these — they name the *role*, so the rhythm can be retuned in one place.

| Token | Value | Use |
|---|---|---|
| `screenHorizontal` | 16dp | Screen edge → content |
| `sectionGap` | 20dp | Between two top-level sections |
| `headerToContent` | 8dp | Section header → the content it labels |
| `listGap` | 8dp | Between sibling rows in a plain list |
| `groupedListGap` | 2dp | Between rows of a connected/grouped block |
| `scrollBottomPadding` | 24dp | Bottom breathing room in a scrolling list |

### The rhythm that matters

Hierarchy comes from **unequal** gaps. A heading must sit closer to the content
it labels than to the section above it:

```
        ↕ 16dp  (section gap: header's own top inset + the column's spacedBy)
[ Section header ]
        ↕ 8dp   (headerToContent)
[ content ]
```

`SectionHeaderV2` carries its own 8dp top inset (`topSpacing`) precisely so this
works when a screen lays sections out in a `Column` with one uniform `spacedBy`.
Pass `topSpacing = Spacing.none` for the first header on a screen, or where a
parent already supplies the gap.

---

## Dimensions

### Padding (`Dimensions.Padding`)

| Token | Value | Use |
|---|---|---|
| `content` | 16dp | Screen gutter |
| `card` | 16dp | Card interior. Matches `content` so card text lines up with unwrapped text |
| `cardCompact` | 12dp | List rows and dense tiles |
| `listRowVertical` | 12dp | Vertical padding of a two-line row |
| `dialog` | 24dp | Dialog / bottom-sheet interior (M3 spec) |
| `empty` | 32dp | Empty-state block |
| `fab` | 16dp | FAB inset from the screen edge |

### Icon sizes (`Dimensions.Icon`)

Five steps with clear jobs, plus avatar sizes. Anything outside this set reads as
a mistake next to its neighbours.

| Token | Value | Use |
|---|---|---|
| `tiny` | 12dp | Legend swatches, trend arrows glued to text |
| `small` | 16dp | Inline with body text; trailing chevron in a button |
| `inline` | 20dp | Inline with a title; row trailing affordance; dense toolbars |
| `medium` | 24dp | **The default** — app-bar actions, list leading icons |
| `large` | 32dp | Glyph inside a tonal circle; prominent standalone glyph |
| `list` / `avatar` | 40dp | Leading avatar / brand circle in a row (M3 standard) |
| `avatarLarge` | 48dp | Profile headers, settings-row circles |
| `hero` | 56dp | The merchant avatar heading a detail screen |
| `cornerBadge` / `cornerBadgeGlyph` | 20 / 12dp | Category badge on a merchant logo in a row (`detailCornerBadge`: 32 / 20dp) |
| `emptyStateGlyph` / `emptyStateContainer` | 32 / 64dp | Empty-state icon + its circle |
| `extraLarge` | 96dp | Whole-screen illustrative icon |

### Component metrics (`Dimensions.Component`)

`minTouchTarget` (48dp) is the accessibility floor for anything tappable —
`GroupedRow` and `ListItemCardV2` enforce it via `defaultMinSize`. `iconButton`
(40dp) is the compact icon-button footprint; pair it with surrounding padding so
the real target still reaches 48dp.

Also here: `progressBarHeight` (8dp — one height for budget, loan and download
tracks), `legendDot` (10dp), `calendarDot` (6dp), `fab` (56dp), `fabBottomInset`,
`fabScrollClearance`, `hairline` (0.5dp), `dividerThickness`.

The Floating nav style is a pill of four icon-only tabs — Home · Transactions · Plan ·
Insights (`floatingNavHeight` 64dp, `floatingNavBottomGap` 12dp above the
system bar) with a sliding selected indicator (`floatingNavIndicatorWidth` ×
`floatingNavIndicatorHeight`, solid `primary` under an `onPrimary` icon, so the
open tab shows at 3:1 or more without relying on a faint tint; each icon's tint
follows how much of the sliding pill is under it, not the selection); a
long-press names the tab. Ask sits beside the pill as a 64dp `primaryContainer`
squircle (`dockedActionCornerRadius` 20dp) holding the owl drawn in full
(`chatDockMascot` 52dp); it rounds into a circle while Ask is open. A tab's one
primary action stacks above Ask at the end edge as a smaller `primary` squircle
(`dockedActionSmallSize` 48dp, `dockedActionSmallCornerRadius` 16dp): Home and
Transactions dock Add, the Plan tab docks Add budget / Add bill / New goal (a section
with nothing in it yet shows its own create button instead). With Ask hidden, the
action takes Ask's slot at full size. The screen calls
`DockNavAction(...)` when `LocalNavDock.current` is non-null and
drops its own FAB, so the bar and the action never stack over content.

Each tab's own first screen ends its header in the user's avatar, clipped to
`MaterialShapes.Cookie9Sided` (`TabProfileButton`, fed by `LocalTabProfile`), which
opens Settings. Pushed screens keep their back arrow instead. It is 40dp (`Icon.avatar`) on
every tab, Home included, with its margin outside the shape: the title and the avatar both
sit on the 16dp content margin, and the last action icon's glyph sits 16dp from the avatar.

### Elevation (`Dimensions.Elevation`)

The app is **flat**. Containers separate via tonal surfaces
(`surfaceContainerLow` / `High`), not shadows. `card` is 0dp. Only genuinely
floating things get elevation: `fab` (6dp), `dialog` (8dp), `bottomBar` (3dp).

### Alpha (`Dimensions.Alpha`)

Only ever apply an alpha to a **strong** colour role (`onSurface`, `onPrimary`,
…). Dimming an already-muted role such as `onSurfaceVariant` stacks two
reductions and drops below the WCAG AA contrast floor — that was the single most
common contrast bug in this codebase. Secondary text should be
`onSurfaceVariant` at full opacity.

---

## Typography

`theme/Type.kt` is the Material scale with two deliberate departures, both aimed
at making hierarchy readable in a dense, number-heavy UI:

1. **Titles and headlines are `SemiBold`, not `Normal`/`Medium`.** Material's
   defaults leave a `titleMedium` heading nearly indistinguishable from the
   `bodyLarge` under it, so screens read as one flat wall. A weight step
   separates them without needing a size step.
2. **Tracking is tightened at the large end, left wide at the small end.** Big
   figures get negative tracking so digits group into one number; 11–12sp labels
   keep Material's generous tracking, which is what makes small text legible.

### Typeface — three choices, Google Sans Flex by default

Settings → Appearance → Fonts picks an `AppFont`; `PennyWiseTheme` maps it to a
`Typography` through `typographyFor(appFont, latinScript, darkTheme)`.

| `AppFont` | Families | Script coverage |
|---|---|---|
| `GOOGLE_SANS_FLEX` (**default**) | `googleSansFlexTypography(grade)`: a family per role — `ROND` 0 for body, label and money, `ROND` 100 for display, headline and title, each at its own `opsz`. `GoogleSansFlexFamily` / `GoogleSansFlexHeadingFamily` are the untuned defaults (`opsz` 18, `GRAD` 0) for text drawn outside the theme | **Latin only.** Arabic, Cyrillic, Devanagari, … fall back per glyph to the system font |
| `SYSTEM` | `FontFamily.Default` for both | Every script |
| `SN_PRO` | `SNProFontFamily` (static files) for both | Latin and Cyrillic |

- **Default and back-compat.** The `app_font` DataStore key is written only when
  the user taps a font, so an absent key means "never chose" and follows
  `AppFont.DEFAULT` (Google Sans Flex); a stored `SYSTEM` or `SN_PRO` is an
  explicit choice and is kept. The font is not part of backups.
- **One variable file.** `core/designsystem/src/main/res/font/google_sans_flex.ttf` is the upstream
  v4.007 Android build instanced with fontTools to the `wght` (100–900), `ROND`
  (0–100), `opsz` (18–57, the sizes the scale uses) and `GRAD` (0–100) axes,
  with `slnt` 0 and `wdth` 100 pinned: about 600 KB instead of 3.9 MB (main's
  two-axis cut was 300 KB). v4.007 is the last release with `GRAD` (v5.000
  dropped it). Going back a release also redraws a few glyphs at the cut the
  app used before (`opsz` 18): the diagonal of `6` and `9` sits slightly
  further out where it joins the bowl (the bowl, bounds and advance are
  unchanged), and at bold weights `¢` is stroked only above and below its bowl
  and `฿` has a split vertical. Every other digit and currency sign draws the
  same. Its OFL notice ships in `assets/licenses/fonts-OFL.txt` (SN Pro's
  too). A new axis costs size: add it only with a role that uses it.
- **Static instances, one per weight.** Each family declares a `Font` for every
  weight 100–900, each pinning `wght`, `ROND`, `opsz` and `GRAD`. Compose picks
  the closest *declared* weight, so without a 700 entry every `*Emphasized`
  style would render at 600, identical to its base. `GoogleSansFlexTypographyTest`
  guards it.
- **New currency signs (#1764).** No shipping Android font has the riyal ⃁ or
  dirham ⃃ sign, so `res/font/currency_signs.ttf` (just those two) sits behind
  every theme family, ahead of the system fallback (`CurrencySigns`, API 29+).
  `CurrencyFormatter` emits a sign only where it can be drawn; unmasked text
  (notifications, exports, AI, share) spells it in letters, and widgets draw
  such amounts as an image (`WidgetText`). The Omani rial stays "RO": no openly
  licensed glyph yet.
- **Roundness.** Headings use `ROND` 100: fully rounded terminals, the
  Expressive voice. Body, labels and money use `ROND` 0, which reads crisper at
  small sizes and in figures. `PennyWiseText` money styles (and `money()`) are
  `ROND` 0 with `tnum` even when sized from a heading role.
- **Optical size per role, never under 18.** Each role pins `opsz` to its own
  font size in sp, floored at the font's default 18 (`OPTICAL_SIZES` starts
  there): `titleLarge` 22, `headlineLarge` 32, `displayLarge` 57. Money styles
  take the optical size of their own size (`heroAmount` is 36, not the body's
  18). Large sizes get finer details and ~1% tighter spacing. Below 18 the axis
  widens advances (`opsz` 12 is ~8% wider), which reflowed body text and
  wrapped "Transactions" in the nav bar, so text at 18sp and under keeps the
  default cut and its widths. `ROND` and `GRAD` never change advance widths.
- **Grade per theme.** Light-on-dark text reads heavier, so the themes differ
  by a notch of grade. The axis has no negative values, so light mode draws
  `GRAD` 20 and dark mode the default 0: light-mode text is a touch heavier
  than before, including light-on-dark text inside the light theme (snackbars,
  filled buttons), since grade follows the theme, not the surface.
  `typographyFor(appFont, latinScript, darkTheme)` picks it.
- **Axis animation only through the quantized cache.** Every axis setting is
  a separate Android `Typeface`, and Compose caches only 16; building fonts per
  frame janks and can crash. Animate an axis only with
  `TextStyle.withFlexAxes(...)` (`GoogleSansFlexAxes.kt`): it snaps `wght` to
  25, `ROND` and `GRAD` to 10 and `opsz` to the `OPTICAL_SIZES` stops, and
  serves families and typefaces from bounded process-wide caches. Never build
  a `Font` or `FontFamily` in a composable. Read the animated value through a
  quantized `derivedStateOf`, so the text recomposes per grid step, not per
  frame. Prefer `GRAD` for emphasis: it thickens strokes without changing
  widths, so nothing reflows; `wght` does reflow. Skip the animation under
  reduced motion (`rememberAnimationsEnabled()`) and when
  `LocalGoogleSansFlexActive` is false (system font, SN Pro, non-Latin locale;
  `withFlexAxes` returns the style unchanged then anyway). Keep one text node
  per label for TalkBack. The places that animate axes:
  - NavDock items and chips/toggles: `GRAD` up when selected or pressed;
  - the collapsing top-app-bar title (`CustomTitleTopAppBar`, `TitleMorph`):
    both the expanded and the collapsed title go from `ROND` 100 at `opsz` 32
    (expanded) to `ROND` 40 at `opsz` 22 (collapsed) in six steps of the
    collapse fraction. Under reduced motion each title holds its resting
    style (expanded `ROND` 100, collapsed `ROND` 40) without morphing, so the
    bar looks the same at rest either way. Bars that never expand (fixed
    bars, `PennyWiseScaffold`'s default bar) take the collapsed cut through
    `barTitleStyle()`, so every bar title matches at rest;
  - the onboarding "PennyWise" wordmark (inside the welcome title): once per
    onboarding, each letter inks in from thin to the title's weight (`wght`,
    with a passing `GRAD` swell), its line breaks held so nothing re-wraps.
    It starts once the title has been drawn, the window has focus and frames
    arrive steadily, not at first composition: on a cold start the splash and
    the starting window cover the app while Compose already runs frames, and a
    sweep timed from composition would finish before anything is seen.
- No wider (`wdth`) cut for the expanded app-bar title: long translated titles
  already wrap, and the axis would add ~120 KB.
- The picker draws each option in its own family, and its tiles grow with their
  text (no fixed height), so the names still fit at a 200% font scale.

### Roles — pick the same style for the same job

| Role | Use |
|---|---|
| `displaySmall`+ | The one hero figure on a screen (`PennyWiseText.heroAmount`) |
| `headlineLarge` | The Analytics period total (`PennyWiseText.amountHeadline`) |
| `headlineMedium` / `Small` | Screen-level totals, dialog titles |
| `titleLarge` | Screen title in a top app bar |
| `titleMedium` | Card heading |
| `titleSmall` | Section header, grouped-list heading |
| `bodyLarge` | Primary row text (merchant, setting name) |
| `bodyMedium` | Supporting row text, descriptions, paragraph copy |
| `bodySmall` | Metadata: timestamps, counts, footnotes |
| `labelLarge` | Buttons, prominent inline actions |
| `labelMedium` / `Small` | Chips, badges, axis ticks, overlines |

### `PennyWiseText` — named styles

Derived from the theme typography (so they follow the user's font choice), for
the jobs the plain roles don't cover:

- **Money:** `heroAmount`, `amountHeadline`, `amountLarge`, `amountMedium`,
  `amountRow`, `amountSmall`. All carry `tnum` (**tabular figures**) so a
  column of amounts lines up instead of shimmering as digits change width.
  An amount never takes a bare `display*`/`headline*`/`title*` role (rounded,
  proportional digits); when no money style matches the size, use
  `role.money()` (body family + `tnum` at that role's size).
- **Counting figures are tabular.** Any amount or percent that changes in place
  (a settling total, a goal ring counting up) uses a money style or, on a plain
  role, `style.tabular()` — proportional digits jitter sideways every frame.
- **Shrink a long figure; don't size it by string length.** The Analytics
  total, the transaction-detail amount and the Period Review headline pass
  `maxLines = 1` and `TextAutoSize.StepBased(PennyWiseText.autoSizeFloor, style.fontSize)`,
  so a long amount shrinks to fit instead of wrapping mid-number or clipping
  into a smaller, wrong-looking figure.
- **Rows:** `rowTitle`, `rowSubtitle`, `metadata`.
- **Structure:** `sectionHeader`.
- **Charts:** `chartLabel` — one style for every axis tick, value label and
  legend, since Canvas text takes a `TextStyle` rather than a Material role and
  each chart used to declare its own literal.

---

## Shape

`theme/Shape.kt`: `extraSmall` 4 · `small` 8 · `medium` 12 · `large` 16 ·
`largeIncreased` 20 · `extraLarge` 28 · `extraLargeIncreased` 32 ·
`extraExtraLarge` 48 (the last three are the M3 Expressive steps).

Reference `MaterialTheme.shapes.*` rather than re-typing
`RoundedCornerShape(16.dp)`. Cards use `large`; grouped-list interiors use
`small`; pill shapes use `CircleShape`.

Expressive accents use `MaterialShapes` (opt-in `ExperimentalMaterial3ExpressiveApi`):
merchant avatars (`BrandIcon`) and the empty-state badge are
`MaterialShapes.Cookie9Sided.toShape()`. Keep these to identity/hero glyphs —
not containers or buttons. Home's shortcut row is the one deliberate exception:
each shortcut keeps its own shape as its glyph, the label under it says what it
opens, and only a queue (Unsorted) carries a count badge. The user picks up to four
in Edit home; defaults are Unsorted, Search, Review and Calendar, the places that
take two or more taps otherwise (Coming up already opens Bills).

Home shows one money answer: the hero (what's left, or this month's spending) with
Safe to spend as a row at its foot. The sections under it are compact rows with one
amount each (budgets: name, status, what's left; accounts: bank, last 4, balance) and
share one heading, `HomeSectionHeader` ("See all", or "Manage" for accounts).

---

## Components

### `PennyWiseCardV2` — the standard card

One card style everywhere: `shapes.large`, `surfaceContainerLow` fill, no
elevation, and — in **dark mode only** — a 0.5dp hairline so the card separates
from an AMOLED-black background where a tonal fill barely registers.

Pass `contentPadding` rather than padding the content yourself, so the ripple on
a clickable card covers the whole surface.

### Grouped lists — `GroupedList` / `GroupedRow` / `GroupedColumn`

The app's one grouped-list pattern: sibling rows share a tonal surface,
separated by a 2dp gutter, with the block's outer corners rounded and interior
corners nearly square. **The shape does the grouping — no dividers.**

```kotlin
GroupedList {
    items.forEachIndexed { i, item ->
        GroupedRow(position = ListItemPosition.from(i, items.size), onClick = { … }) {
            IconTile(icon = …, containerColor = …, contentColor = …)
            RowLabels(title = …, subtitle = …)
            Icon(Icons.Default.ChevronRight, null, Modifier.size(Dimensions.Icon.inline))
        }
    }
}
```

`ListItemPosition.toShape()` in `ui/components/cards/ListItemCardV2.kt` is the
**single source of truth** for grouped corners. It used to exist in four places
(Home, Settings, `PreferenceSwitch`, `ListItemCardV2`) with three different
corner radii and three different gutters — which is why Settings and Appearance
never quite matched. Don't re-add a local copy.

Helpers:
- `IconTile` — the tinted circle that leads a settings-style row (fixed circle
  and glyph sizes, so a 24dp glyph in one row and 20dp in the next can't happen).
- `RowLabels` — title + supporting text, weighted to fill. Supporting text is
  `bodyMedium`/`onSurfaceVariant`, not `bodySmall`: at 12sp the second line of a
  two-line row is genuinely hard to read, and the colour role already carries
  the "secondary" signal.

### `ListItemCardV2` / `TransactionItem` — transaction rows

Leading avatar (`Icon.list`), title + one metadata line, trailing amount in
`PennyWiseText.amountRow`. The subtitle here stays `bodySmall` on purpose: it's a
joined metadata string ("9 Jan · 3:42 PM · Food · Bal ₹1,234"), not prose.

The avatar (`TransactionAvatar`) leads with a bundled merchant logo. The row's
category, or a status the logo would hide ("Needs a category", split), then sits
on it as a `cornerBadge` (20dp circle, 12dp glyph) at the bottom end, ringed in
the row's fill. Without a logo the category glyph is the avatar itself and there
is no corner. Transfers carry no corner. `TransactionCornerBadge` puts the same
badge on a `BrandIcon` (account history, suggested bills).

`TransactionItemSkeleton` derives its geometry from the same tokens, so rows
don't shift or change height when data arrives.

### `SectionHeaderV2`

`titleSmall`/SemiBold on **`onSurface`**, not `primary` — when every heading is
accent-coloured none of them stands out and the accent stops meaning "this is
actionable". The accent belongs to the `action` slot on the right, which *is* a
control. A fixed minimum height keeps headers with a "View All" link the same
height as headers without one.

### `PennyWiseEmptyState`

Tonal cookie-shaped icon badge → headline → one line of explanation → optional action.
Spacing is deliberately **uneven** (icon→headline gap larger than
headline→description) so the three read as one grouped unit. The description is
width-capped so centred text doesn't wrap into an awkward shape.

### `PennyWiseScaffold` / `CustomTitleTopAppBar`

All screens use `PennyWiseScaffold` for consistent system-bar and app-bar
handling — no raw `Scaffold`. Pass `title` for its plain top bar, or a
`CustomTitleTopAppBar` through `customTopBar` for the collapsing one. The
scaffold also takes `snackbarHost`; tab screens under the overlaid nav bar pad
it by `Dimensions.Component.bottomBarHeight`.

- Bar titles are start-aligned, collapsed or not. The back arrow is `BackButton`
  and a list screen's "+" is `AddFab` (the accent, like the docked action);
  don't hand-write either.
- `CustomTitleTopAppBar`'s expanded bar on a pushed screen (back button) is the
  M3 Expressive `LargeFlexibleTopAppBar`, with heights from the
  `Dimensions.Component.appBarExpandedHeight*` tokens. A tab root has no back
  button, so it gets its own header with no empty top row: optional **overline**,
  the big title, then the screen's actions and the tab avatar on the same row,
  starting `appBarTabTopRow` under the status bar. Home puts its greeting there.
  Both collapse into the same single-row bar.
- Titles use `titleLarge` collapsed and `headlineLargeEmphasized` expanded
  (one of the emphasized hero moments below).
- **Overline** (optional): a short label above a tab's title ("November" over
  "Transactions", "Your spending" over "Insights").
- Screens sit on the flat `background`. No gradient or cover banner behind a
  header.
- **Subtitle** (optional, on `CustomTitleTopAppBar`): one short line of context the
  screen would otherwise lose on scroll — e.g. Transactions shows the active
  period, because its period chip hides when the list scrolls. It shows in
  both bar states and makes the expanded bar one step taller. Don't repeat the
  title or invent data for it; leave it `null` when there's nothing to add.

### Choices and progress (Material 3 Expressive)

- **One-of-N choice rows** → `ConnectedChoiceRow` (a connected `ToggleButton`
  group). Don't use `SegmentedButton`; Expressive replaces it.
- **Picking a value from a Settings row** → `SettingsChoiceSheet`, a bottom sheet
  of radio rows that opens on the current choice and fits long lists (31 days,
  every currency).
- **Dialogs vs sheets.** Anything the user *fills in* (text fields, pickers,
  choice rows, toggles, a list to pick from, content long enough to scroll)
  goes in `PennyWiseFormSheet`: a full-width bottom sheet that opens expanded,
  keeps its title on top and its actions pinned above the keyboard
  (`FormSheetButtons` for Cancel + confirm), and scrolls the form between them.
  `AlertDialog` is only for short confirmations and messages: a sentence or
  two and at most two buttons. A centred `Dialog` with form fields inside is
  too narrow on phones; don't add new ones.
- **Page / section / dialog loading** → `LoadingIndicator()`. Tiny inline
  spinners inside buttons or rows stay `CircularProgressIndicator`.
- **Activity progress** (scan, import, export, download) → the moving,
  indeterminate or animated `LinearWavyProgressIndicator`. **Data meters**
  (budget used, goal saved, loan repaid, category share, card utilisation) →
  `WavyMeter`: a determinate wave that stands still (no travel, no stop dot),
  `dense = true` in list rows. Glance widgets and tiny goal rings stay flat.
- **Corners.** No sharp corners: grouped rows join at `shapes.small` (8dp),
  menus and snackbars use `shapes.large`, filled and outlined text fields use
  `RoundedField` (all four corners, no underline). Full-bleed bottom sheets keep
  the library shape (rounded top, flush with the screen edge).
- Motion comes from `MotionScheme.expressive()` in `PennyWiseTheme`; read
  specs from `MaterialTheme.motionScheme` instead of hand-rolled `tween`s.
  **Spatial** specs (offset, size, scale, rotation) are springs that
  overshoot: `fast` for small parts, `default` for cards/panels, `slow` for
  full-screen moves. **Effects** specs (alpha, colour) don't overshoot — also
  use them for bounded data values (progress fractions, chart sweeps), where
  a bounce past 100% reads as wrong. `tween` stays only inside
  `infiniteRepeatable` loops or where a duration is load-bearing.
- **Motion language.** Generic transitions live in
  `ui/animations/PennyWiseMotion.kt` (`pwEnter`, `pwFadeIn`/`pwFadeOut`,
  `pwExpand`/`pwCollapse`, `pwPush`/`pwPop`, `StaggeredEntrance`,
  `rememberEntranceDone`, `staggerDelayMs`, `rememberAnimationsEnabled`);
  use them before hand-building a fade/slide/expand. No default-spec
  `fadeIn()`, `expandVertically()`, `animate*AsState` etc. — always pass a
  `motionScheme` spec.
  1. **Chrome moves, money settles.** Position/size/shape use spatial specs
     (`fast` < 48dp parts, `default` cards/sheets/panels, `slow` full screens);
     amounts, percents, arcs, bars, alpha and colour use effects specs. A number
     never passes through a value it doesn't have. An amount's own drift and
     size settle, and a programmatic scroll to a scroll boundary, are effects
     too: an overshooting spring would jiggle the figure or hit the clamp.
     A meter's status colour (a budget bar turning warning at 70%, error
     once over) comes from the target value, not the bar on screen, so the bar agrees
     with the status text beside it for the whole ease; text on it uses the
     matching `on*` role.
     Data meters (`WavyMeter`, the big `GoalRing`) fill from empty once, the
     first time they show loaded data (`animateMeterFraction`, saveable; dense
     list rows start settled, Plan's budget cards opt in), then ease to new
     values. A meter hidden with amounts goes in `HideableMeter`, so revealing
     them doesn't replay the fill.
  2. **One beat per change** — no staggering digits or sibling figures.
  3. **Short travel.** Slides are a fraction of the screen (a few dp for
     content, a quarter of the bar for chrome, a quarter of the screen for a
     screen push), never full-width by default.
  4. **No bounce on data; no scale-in on icons or content** (Material reads
     scale as elevation) — fade them. The one exception is the one-shot Pro
     purchase celebration in `UpgradeSheet`, which springs its icon in on
     `fastSpatialSpec()`. Empty states and success checks don't scale.
  5. **Stagger once**, on a screen's first entrance: `StaggeredEntrance` with
     `delayMs = staggerDelayMs(index)` and `skip = rememberEntranceDone()`
     (saveable). One step and cap for every screen — don't re-type `50L * …`.
     Scrolling lists and returning to a tab don't stagger. A screen that
     arrives on a nav transition doesn't stagger either: the push is its
     entrance (`StaggeredEntrance` reads `LocalNavEntrance`).
  6. **"Remove animations" means content is just there.** Compose zeroes
     durations itself; skip `delay`-based choreography too
     (`rememberAnimationsEnabled()`, re-read on every resume — key `delay`
     effects on it so a pending delay drops when it turns off), and draw
     infinite loops (typing dots) as their static frame.
  7. **Shared elements** (the transaction icon from list to detail) move their
     bounds on `defaultSpatialSpec()` via `sharedElementIcon`, not Compose's
     default bounds spring.
  - **Scan progress** eases the worker's fraction on `fastEffectsSpec()`, indeterminate
    until the total is known; a new scan (work id) starts at its own value, not from 100%.
  - **Insights donut** sweeps in clockwise (an angular clip on `slowEffectsSpec()`, `sweepIn()`)
    when the chart appears; slices, legend and taps stay as they are; refreshing it doesn't replay it.
- **Navigation motion.** Both nav hosts (`PennyWiseNavHost` and each tab's
  stack in `MainScreen`) speak one language from `PennyWiseMotion.kt`. A push is
  `pwPush`: the new screen rises a quarter of the screen on the default spatial
  spring as it fades in, and the screen under it fades out. A pop is `pwPop`:
  the top screen sinks a quarter and fades. A back swipe previews with
  `pwPredictivePop`: the top screen stays opaque and shrinks toward 90% under
  the finger (the platform's predictive-back look, the one sanctioned scale on
  content), so the screen it returns to shows around it with no double
  exposure; it fades only once the swipe commits, and cancelling scrubs it
  back. Its linear `tween`s are load-bearing — the finger is the clock. The
  travel is vertical, so it reads the same in RTL. A tab switch is a fast
  effects fade-through, never a slide; Home and Transaction detail cross-fade
  so the brand icon can fly between them. The bottom bar and its docked action
  are chrome above the stacks: they show and hide with their own motion and
  never slide with a screen. A screen's own `BackHandler` (bulk selection,
  App Lock, an editor sub-page) registers after the hosts, so it gets the
  gesture first; a plain `BackHandler` shows no preview, which is right for
  "undo a mode" backs.
- **A new look spreads as a circle.** Changing the theme, palette, accent,
  AMOLED or font in Appearance doesn't snap every colour at once: `ThemeReveal`
  (around `PennyWiseTheme` in `PennyWiseApp`) takes a still of the old frame and
  the new look grows over it as a circle from the control just tapped, on
  `slowSpatialSpec()` (an overshoot past the far corner can't be seen). It clips;
  nothing scales. Dialogs and sheets are other windows and just swap; with
  "Remove animations", or while App Lock's cover is up (the still draws above
  it), the whole theme just swaps. A change with no touch in the last second
  behind it (a backup restore) spreads from the centre. The still covers the
  bars too, so the status and navigation bar icons each keep the old light/dark
  until the circle has passed that bar's two corners.
- **Lazy list rows animate.** Keyed `items(…, key = …)` rows pass
  `Modifier.animateItem()` on the item's root composable, so rows slide on
  insert, remove and filter instead of jumping. It needs a stable, unique
  key, and must sit on the item root (e.g. the `AnimatedVisibility`, not the
  card inside it). Chat rows pass
  `animateItem(fadeInSpec = null, fadeOutSpec = null)`: every chat row swaps
  in place (the streamed reply for its saved message, the Add card for its
  "Added …" line), so a fade would draw one over or under the other; they
  only slide. The typing/streaming reply shares one keyed slot.
- **Amounts roll like an odometer** (`AnimatedCurrencyText`, planned by
  `odometerPlan` in `OdometerDiff.kt`): only the digit slots that changed roll,
  up when the amount grew and down when it shrank, all in one beat (rule 2: no
  staggered digits, which would show a number neither side has), on
  `slowEffectsSpec` (no overshoot). It stays one `Text`, so `maxLines`,
  `autoSize` and TalkBack are the plain text's; the roll is drawn over it from
  that layout. It swaps instead of rolling on first show, when either side is
  the privacy mask (hiding amounts isn't a value change), under reduced motion,
  when the text doesn't fit one line, when `autoSize` picks another size, and
  when a new amount arrives mid-roll. Pass `decimalSeparator =
  CurrencyFormatter.decimalSeparator(currency)`: without it `KWD 12.345` →
  `KWD 13` can't be told from a thousands group and rolls the wrong way. Key
  it by what the figure is (`key(currency) { … }`, plus anything that turns it
  into another figure, like the hero's budget and over/left state): another
  currency or another figure is a first show, not a smaller or larger number.
- **"Receipt settled"** (`SettledCheck`): only after the user's own save is
  written — never on load, import or a failed save — the item's avatar gives
  way to a check (fade + cookie→circle morph, no scale), with
  `HapticFeedbackType.Confirm`, held `SETTLED_HOLD_MILLIS`. Transaction detail
  Save and Subscriptions mark-paid swap the avatar; the chat's Add card swaps
  its Cancel/Add buttons for the check. Its "Added …" line is written first
  (a process death in the beat must not lose the acknowledgement); the card
  stays drawn, settled, under it for the beat, then goes. With "Remove
  animations" every settle skips the beat and the check (the chat's would
  hold Send), but the haptic still lands.
- **Celebrations** (`ui/components/celebration/Celebration.kt`): a ~1.2 s
  confetti burst of theme-coloured cookies and sparkles, with
  `HapticFeedbackType.Confirm`, for a moment the user earned (a goal shown as
  reached, a new achievement tier, a budget cycle that ended under every
  monthly limit, a weekly guess within 15%). Each moment has a key claimed once
  in DataStore (`celebrateOnce` / `claimCelebrations`, device-only), so it never
  repeats; the first Achievements visit and the first goal opened on a device
  (or since a restore) record what was already earned without confetti. It draws
  over the screen and takes no touches; with "Remove animations" nothing plays,
  haptic included, and the screen's own reached/earned state stays the static
  mark.
- **A screen of sibling money figures enters as one group.** Period Review
  fades its loaded content in once on first visit — fade only, no travel,
  saveable flag — instead of staggering its cards (rules 1, 2 and 5); later
  periods, and coming back, just appear.
- **Buttons morph on press.** Every Material button passes
  `shapes = ButtonDefaults.shapes()` (icon buttons:
  `IconButtonDefaults.shapes()`) unless it sets a deliberate custom `shape`.
- **Tappable list rows morph too.** `GroupedRow` (with `onClick`) and
  `ListItemCardV2` (with `onClick`) render as M3 `SegmentedListItem`s: same
  resting corners, plus the native press/focus morph to `shapes.large`.
  Static rows stay plain surfaces.
- **Chips** use the `shapes =` overload (`FilterChipDefaults.shapes()`), which
  morphs on press and selection. Pass `colors` explicitly; the overload
  otherwise defaults to tonal colours.
- **Single-choice menus** use `SelectableDropdownMenuItem` with
  `MenuDefaults.itemShape(index, count)`, a check in `selectedLeadingIcon`
  and `MenuDefaults.selectableItemColors(containerColor = Color.Transparent)`.
  The transparent container matters: the classic `DropdownMenu` surface
  differs from the item fill, and without it every row reads as a tile.
  Action menus stay `DropdownMenuItem`. Include/exclude lists whose items are
  all ticked by default keep checkbox rows (their icons identify them).
- **Emphasized type** (`*Emphasized`, one weight step heavier, same font) is
  for hero moments only: the Home hero amount — this month's spending in the
  expanded `BalanceCard` — the transaction-detail amount, the Period Review
  headline (each currency card's spend; all three are
  `PennyWiseText.heroAmount`), and the expanded app-bar title. Counting
  figures — amounts and percents — are tabular (see Typography).
- The app module opts into `ExperimentalMaterial3ExpressiveApi` globally
  (`app/build.gradle.kts`), so no per-file `@OptIn` is needed.

### Home-screen widgets (Glance)

Glance has no Material components, shapes or custom fonts, so widgets echo the
Expressive look with what RemoteViews can draw (shared parts in `widget/WidgetUi.kt`):

- **Shapes.** The + is a squircle (corner = a third of its side, like the
  docked +); category avatars stay circles, as in the app's list; goal rings
  (bitmaps) leave a round-capped gap between the saved arc and the track.
- **One hero figure per widget**, sized to the space: the layout hands spare
  height to it (weighted spacers, rows that grow, a ring sized to the cell)
  rather than leaving a gap under a small block. Titles are `titleMedium` bold;
  meters are thick and round-ended (`WidgetDefaults.barHeight*`).
- **One UI scales widgets.** It lays a widget out at a larger virtual size (a
  4×2 is ~500×267dp, `hsResizeRatio` ≈ 0.71) and scales it down, so the size
  buckets above 240dp tall are real there; check proportions, not dp, on a Samsung.

---

## Colour

Material You dynamic colour on Android 12+, a branded Rose Pine palette
(`ThemeStyle.BRANDED`), and an AMOLED override that swaps the surface ramp for
true black. Always use semantic roles — never hard-code a colour.

Custom `ColorScheme` extensions in `theme/Theme.kt`: `success`, `warning`,
`income`, `expense`, `credit`, `transfer`, `investment`, `loan`. Each picks its
light/dark base, then `readableOn()` nudges it toward black/white (in Oklab, so
a red stays a red) just far enough to reach 4.5:1 on that scheme's surfaces.
Always use these getters, never a `*_dark` / `*_light` constant (the only
exception is Glance widgets, which have no `ColorScheme`). When something else
must change with the theme, check `isAppInDarkTheme()`, not
`isSystemInDarkTheme()`: Appearance can force Light or Dark regardless of the system.

### Contrast

WCAG AA, unrounded: **4.5:1** for text, **3:1** for large text (≥ 18sp, or
14sp bold) and for marks you need to see (icons, progress, chart lines,
outlined controls). Shared roles stay at 4.5:1 even where they're drawn large,
because the same role also renders small labels.

- **Neutral surfaces** (`neutralSurfaces`) are `background`, `surface`,
  `surfaceVariant` and the five `surfaceContainer*` roles. `onSurface`,
  `onSurfaceVariant`, `primary`, `error` and every semantic colour must read on
  all eight.
- **`secondary` and `tertiary` are fills, not ink.** Mihon-style palettes
  make them pale badge colours (Lavender light's tertiary is 1:1 on its
  surfaces), so they aren't contrast-checked on surfaces. Text uses
  `onSurface` / `onSurfaceVariant` / `primary` / a semantic token; if a label
  must carry one, pass it through `readableOn()` against what it sits on.
- **On a coloured fill**, use the fill's own `on*` role, plus a sign, label or
  icon. Semantic colours on `primaryContainer` & co. are not guaranteed.
  A whole card of content (Home's hero) wraps itself in
  `onColoredFill(fill, ink)`: text roles become the ink, `primary` is nudged
  until it reads there (a Mihon palette can make `primary` the fill itself),
  `outline` becomes a 3:1 mark. A semantic colour that must keep its hue there
  goes through `readableToneOn(fill, listOf(expense_light, expense_dark), …)`,
  with `GRAPHIC_CONTRAST` for a chart line: it stays as it is where it reads,
  else the most colourful of its light and dark bases that does wins (a pink
  nudged dark onto a pale card goes brown; light theme's red still reads).
- **Where a colour already meets its floor, don't move it.** `readableOn`
  returns it unchanged then; build on that rather than on a fixed new colour.
- **Pressed and focused.** Material's state layer is the content colour at
  10% (`STATE_LAYER_ALPHA`) over the whole component, text included, so it
  pulls text and fill together. Text on a clickable card is checked under it
  (`readableOn(…, layers = listOf(ink.stateLayer()))`). On a mid-tone fill no
  ink survives it, so the fill makes the room: `clickableFillFor(ink)` nudges
  the card's colour a touch, hue kept.
- **Hue is kept.** `readableOn` moves a colour's Oklab lightness and keeps as
  much chroma as sRGB allows there, so red on a teal card becomes pink, not
  grey. Text on a mid-tone card still ends near white or black, so a colour
  that carries meaning there also gets a mark (the hero's trend arrow), which
  only needs 3:1 and keeps more hue.
- **A surface wash on a coloured card** (the hero's currency chip at 65% surface) takes
  the surface's tone, so it takes the surface's ink, not the card's:
  `onSurfaceWash(fill, cardInk)`. White ink on a teal card is white on pale
  teal there.
- **A custom fill** (a semantic or category colour as a background) has no
  `on*` role, so pass `fill.bestInk()` explicitly. `contentColorFor()` can't
  infer one, and black-or-white always clears 4.58:1.
- **A colour on a wash of itself** (a category glyph or a chip label on its
  own 12–20% tint) goes through `inkOnWash(color, alpha)`; pass
  `GRAPHIC_CONTRAST` for an icon. `CategoryIcon(washAlpha = …)` does this for
  you, and a bare `CategoryIcon` already reaches 3:1 on any surface.
- **Meters** (`WavyMeter`, `GoalRing`, `readableProgressColors`) keep their
  colour where it reads at 3:1 on the card, and move the track if it doesn't read
  there. A colour lost on its card (preset yellow on white, Tako dark's primary
  on the hero) is nudged to 3:1 instead: a track dark enough for it looks like
  the filled part.
- **Alpha**: check the composited colour, not the base. Never dim
  `onSurfaceVariant` (see Alpha).
- Hand-built schemes (default, Rosé Pine) go through `withReadableInk()`. It
  fixes text roles and on-colours and leaves fills alone, so the look holds.

### Surfaces

- **Light ramps** run Lowest (lightest) → Highest (darkest); dark ramps run the
  other way. Equal adjacent tones are fine; a reversed ramp isn't.
- **AMOLED** is dark-only. `withAmoledSurfaces()` makes background/Lowest true
  black and keeps a raised ramp above it, so cards still separate. It changes
  surfaces, so every ink is re-checked against them (the tests do).

### Guard tests

`SchemeContrastTest` (and `PaletteContrastTest` for the fixed palettes;
`ColoredFillContrastTest` for the hero card and its wash; `MeterContrastTest`
and `ChartMarksTest` in the app for meters and Insights charts) assert
the floors above for every theme and accent in light, dark and AMOLED: each
`on*`/fill pair (including inverse), and every text and semantic ink on every
neutral surface; the hero also under its press layers. A new palette or
accent that fails can't merge. Dynamic (wallpaper) colour can't be
unit-tested, so check it on a device.

### What colour means

Most transactions are spending, so the common case stays quiet and red keeps
its meaning:

- **Spending uses `spending`**: `expense` red by default, `onSurface` when the
  user turns off Appearance → "Red for spending". On a coloured container, use
  that container's `on*` role. The sign ("-"), a label or an icon tells it
  apart, never colour alone.
  A bill that isn't paid yet is not spending: its amount is `onSurface`.
- **Income** uses `income`, with a "+".
- **Credit, transfer, investment, loan** keep their own tokens.
- **Otherwise red (`expense` / `error`) or `warning` only for a problem**: over budget,
  overdue, a negative net or balance, low balance, limit exceeded, errors.
  Name the problem or add an icon too: red alone fails colour-blind users.
- **Never use `secondary` or `tertiary` as a status.** They are palette
  accents, so tertiary is pale lilac in one theme and dark green in another.
  "Getting close" (budget ≥ 70%, card utilisation) is `warning`.
- **Charts keep series colours** (the expense line, legend dots): series need
  to be told apart. Hue alone isn't enough, so label them or vary the marker/line.
- **Identity colours** (categories, merchants) stay.

**The accent (`primary`) marks what you can act on or what is in a state:**
buttons and text actions, the FAB / docked nav action, the selected nav tab,
chip, toggle or segment, switches and other M3 controls, focus and cursor,
activity progress, and the one hero CTA on a screen. Structure stays neutral:
static headings and labels use `onSurface`, decorative icons (info rows, card
and dialog headers, empty states, banners) and secondary figures use
`onSurfaceVariant`, at full opacity. Semantic roles (income, expense, error…),
chart series and category/merchant identity colours keep their colour. If a
tinted thing can't be tapped and isn't selected or in progress, it shouldn't be
`primary`.

---

## Accessibility checklist

- [ ] 48dp minimum touch target on everything tappable
- [ ] Secondary text is `onSurfaceVariant` at full opacity (no stacked alpha)
- [ ] Light **and** dark theme checked
- [ ] Dynamic colour + branded + AMOLED all checked
- [ ] Status colours come from `warning` / `error` / semantic tokens, never `tertiary`
- [ ] No text in `secondary` / `tertiary` (they are fills)
- [ ] Ink on a custom fill is `fill.bestInk()`, not inherited
- [ ] Font scaling to 200% doesn't clip or overlap
- [ ] Section headers carry `semantics { heading() }` (`SectionHeaderV2` does)
- [ ] Decorative icons pass `contentDescription = null`; meaningful ones don't

## Previews

```kotlin
@Preview(name = "Light")
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ComponentPreview() {
    PennyWiseTheme { /* component */ }
}
```

## Resources

- [Material 3](https://m3.material.io/) · [Material Theme Builder](https://m3.material.io/theme-builder)
- [Material Symbols](https://fonts.google.com/icons)
- [Contrast checker](https://webaim.org/resources/contrastchecker/)
