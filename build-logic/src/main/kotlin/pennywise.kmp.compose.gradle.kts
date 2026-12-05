// A Kotlin Multiplatform library that renders Compose Multiplatform UI: the
// Android + iOS library setup plus pennywise.kmp.compose-base (the Compose
// runtime, the Material 3 Expressive opt-in and :app's stability config).
// A module that owns strings or drawables adds components-resources itself.
plugins {
    id("pennywise.kmp.library")
    id("pennywise.kmp.compose-base")
}
