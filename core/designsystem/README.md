# :core:designsystem

`PennyWiseTheme`, the `ui.theme` tokens, fonts, `LocalBlurEffects`, the
overscroll effect and the appearance enums. See `docs/architecture.md`
(`:core:designsystem`) for what belongs here.

- **May depend on:** no project module.
- **Owner:** maintainers

Still an Android library (`pennywise.android.compose-library`), unlike the other
`core/*` modules. It becomes a Compose Multiplatform module (`pennywise.kmp.compose`)
when the design system is shared with iOS; until then KMP modules can't depend
on it, and `pennywise.kmp.feature` wires in `:core:ui` only.
