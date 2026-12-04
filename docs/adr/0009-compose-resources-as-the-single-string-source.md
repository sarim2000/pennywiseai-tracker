---
status: proposed
---

# Compose resources are the single source for UI strings

Android has about 3,550 strings and 150 plurals in 41 `app/src/main/res/values/strings*.xml` files, plus one file in each feature module, translated into 14 locales on Crowdin ([crowdin.yml](../../crowdin.yml)). iOS has 1,540 keys in [`Localizable.xcstrings`](../../iosApp/iosApp/Localizable.xcstrings) (English and Arabic), separate catalogs for the widget and Share extensions, and Shortcut phrases in `en.lproj`/`ar.lproj`. None of the iOS strings are on Crowdin. Shared Compose screens need one catalog both platforms read.

We use Compose Multiplatform resources: `core/resources/src/commonMain/composeResources/values*/strings.xml`, with plurals. Crowdin's source paths point there. Strings move one feature at a time, starting with the pilot slice, by a converter script that carries every locale and keeps each file's existing Crowdin translations.

Two surfaces keep their own files:

- **Android-only surfaces** (notifications posted by workers, Glance widgets, tiles, manifest labels, notification channels) keep a small set in `app/src/main/res`. A test checks the two sets don't share keys.
- **iOS-native surfaces** (App Intents and Siri phrases, WidgetKit, the Share extension, Info.plist permission text) get their `.xcstrings` generated from the common source by a script, one catalog per target. The Shortcuts are redesigned from Android's feature set, so their phrases are new keys too.

## Rejected alternatives

- **moko-resources.** Another plugin and code generator, which CMP resources make unnecessary.
- **Keep two catalogs.** That's how the two apps drifted: iOS has 2 languages, Android 14.
- **Keep Android `strings.xml` and read it from iOS.** Common Compose code can't reference `R`, and the format syntax still needs converting.

## Consequences

- The converter must translate Android format syntax (positional `%2$02d`, `%%`), escapes (`\'`, `\"`, `\n`, `\@`), CDATA and markup, and plurals. Compose resources don't style markup, so styled strings become `AnnotatedString` builders.
- Tests check rendered output, not just files: [`StringPlaceholderParityTest`](../../app/src/test/java/com/pennywiseai/tracker/resources/StringPlaceholderParityTest.kt) moves to common and checks the converted syntax. Golden tests cover Arabic plural categories, the `ar-rSA` → `ar` fallback, bidi isolation of amounts and names, and escapes. iOS checks per-app language selection and that resources are present in the archived app, not just debug builds.
- The legacy iOS strings aren't carried over: Android's strings are the source, and new keys are added only for iOS-only flows (Shortcuts setup, Foundation Models availability). The legacy Arabic iOS translations go into the Crowdin translation memory as suggestions, so none are lost.
- Each feature PR updates `crowdin.yml` and the source-path triggers in `.github/workflows/crowdin.yml` for the files it moves.
