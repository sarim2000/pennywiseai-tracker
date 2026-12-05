# :core:resources

Compose resources, the single source of strings for every locale, plurals, drawables (brand logos, avatars, mascot) and fonts.

- **Belongs here:** Files under `src/commonMain/composeResources`. Crowdin points here.
- **Doesn't belong here:** Kotlin logic beyond the generated `Res` accessors.
- **May depend on:** None.
- **Package:** `com.pennywiseai.core.resources`
- **Owner:** maintainers

Built with `pennywise.kmp.compose` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
