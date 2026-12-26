---
status: proposed (spike S3 confirms it, see docs/spikes/s3-di.md)
---

# Dependency injection: Metro in common code, Hilt at the Android boundary

Android wires 58 `@HiltViewModel` classes (56 in `app`, 2 in the feature modules) and 15 `@HiltWorker` workers with Hilt, which is Android-only. iOS builds its graph by hand in [`SharedDataGraph`](../../shared/src/commonMain/kotlin/com/pennywiseai/shared/data/SharedDataGraph.kt), which doesn't scale to that many ViewModels. Common code needs a DI approach that runs on both platforms without rewriting the Android graph in one step.

We use **Metro** (compile-time, Kotlin Multiplatform, Dagger-like) for common code, adopted in stages. Hilt keeps owning the Android component hierarchy: Application, Activity, ViewModel and Worker. Hilt hands the instances it owns (the database, DAOs, preferences) to the Metro graph through one `@Includes` bindings interface, and Hilt owns the Metro graph as a singleton. Metro's `includeHilt()` interop is **not** used while Hilt's own processor runs in the same module: spike S3 found it fails `:app` with "@Binds declarations may not have scopes" on existing Hilt modules, and a graph that merged Hilt modules would build a second database. Until spike S3 and the first migration wave prove a full replacement equivalent, the Android Hilt graph supplies common ViewModels through a factory at the boundary. Every scoped instance has exactly one owner: either Hilt or Metro, never both. Metro is optional for the pilot slice; its ViewModel can take constructor arguments from a hand-written factory instead.

Spike S3 compiled a real `app` slice with Metro 1.6.1, Room KSP and Hilt together on Kotlin 2.4.21: one common ViewModel with `SavedStateHandle` in a KMP module (Android and iOS), one repository chain from Hilt's `PennyWiseDatabase` into a Metro-owned singleton, and one `@HiltWorker` using that repository. A test against the real Hilt component shows one owner per scoped instance, and incremental build times stayed within noise of `main`. Koin remains the fallback if a later Kotlin or Metro release breaks this; it would replace this ADR.

## Rejected alternatives

- **Hilt everywhere.** It doesn't run on iOS.
- **A hand-written graph like `SharedDataGraph`.** Manageable for a facade, not for about 58 ViewModels and their dependencies.
- **Replace Hilt on Android in one step.** Workers, receivers, Glance widgets and the tile all enter through Hilt today, and a big-bang switch would mix a DI rewrite into the code moves.
- **Koin as the first choice.** Resolution happens at runtime, so missing bindings surface on device instead of at compile time. It stays the fallback.

## Consequences

- A moved ViewModel is a common `ViewModel` built by a factory. Android binds the factory in Hilt; iOS gets it from the Metro graph in the umbrella framework.
- Two DI systems run on Android during the program. Hilt is removed from `app` only after Metro covers workers, receivers and Glance, as the last cleanup step.
- Metro, Kotlin and KSP versions are coupled and go in Renovate's approval-required group.
