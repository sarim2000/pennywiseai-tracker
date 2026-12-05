# :core:platform

Interfaces that each platform implements: notifications, scheduling, biometrics, file picker, share sheet, PDF text, image text (OCR), `LlmService`, haptics, clipboard, URL opener, entitlements, `PlatformCapabilities` and `AppInfo`.

- **Belongs here:** Interfaces and small value types only. `:app` implements them for Android; Swift implements them for iOS.
- **Doesn't belong here:** Implementations, Android or UIKit types.
- **May depend on:** `:core:model`, `:core:common`.
- **Package:** `com.pennywiseai.core.platform`
- **Owner:** maintainers

Built with `pennywise.kmp.library` (`build-logic`, see `docs/architecture.md`). Its
`commonMain` compiles for Android and iOS, so it imports no `android.*`,
`java.*`, `javax.*` or `R` (`ArchitectureTest`), and a new project
dependency needs a line in `config/architecture/module-graph.txt`
(`ModuleGraphRatchetTest`).
