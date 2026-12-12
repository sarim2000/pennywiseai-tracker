---
status: proposed
---

# One database with profile rows, on both platforms

Android and iOS model local profiles differently.

- **Android** keeps every profile in one `PennyWiseDatabase`. `profiles` holds Long IDs; the first-run callback seeds Personal (`ProfileEntity.PERSONAL_ID` = 1) and Business (2), and `ProfileDao.deleteById` refuses to delete either. `transactions.profile_id` is nullable: a transaction's profile is its own `profile_id` if set, else the profile of its account (looked up by `bankName_accountLast4` in `account_balances`), else Personal ([`ProfileFilters.kt`](../../app/src/main/java/com/pennywiseai/tracker/domain/model/ProfileFilters.kt)). `account_balances` and `recurring_transactions` carry `profile_id`. Categories, tags, cards, merchant mappings and exchange rates have no profile column and are shared by every profile. The selected profile, or none for "All profiles", is a preference.
- **The legacy iOS app** keeps each profile in its own file ([`SharedDatabaseFactory.ios.kt`](../../shared/src/iosMain/kotlin/com/pennywiseai/shared/data/local/SharedDatabaseFactory.ios.kt)), with a profile catalog, a Shortcut destination profile and a resumable per-file erasure in `UserDefaults` ([`LocalProfiles.swift`](../../iosApp/iosApp/App/LocalProfiles.swift)).

An earlier draft of this ADR kept a file per iOS profile, because merging existing iOS ledgers into one Android-style file would collide on Android's global unique keys (transaction hash, category and tag names, card bank and last four, FX pairs). The iOS app has no users ([ADR-0004](0004-one-kmp-codebase-with-compose-multiplatform.md)), so there are no ledgers to merge.

## Decision

Both platforms use Android's model: one canonical `PennyWiseDatabase` ([ADR-0005](0005-android-schema-is-canonical.md)) with `ProfileEntity` rows and the `profile_id` columns.

- iOS gets exactly Android's profile behaviour: the same Personal and Business defaults, the same inheritance rule, the same profile filter and "All profiles" view, and the same global unique keys.
- Deleting a profile and erasing data work as they do on Android. iOS adds no erasure of its own.
- The legacy file-per-profile design is dropped, and so are its separate ledgers and the Shortcut destination profile. Where a Shortcut needs a profile, it follows Android: a captured bank message gets its account's profile, as an Android SMS does, and a quick add uses the selected profile, as Android's Quick Add does.
- Shared repositories filter by profile the way Android's do today. There is no per-file database handle to pass around.

## Rejected alternatives

- **One database file per iOS profile.** It was needed only to migrate existing iOS ledgers without key collisions, and there are none. It would be a second storage path that makes iOS profiles behave differently from Android's: no "All profiles" view, separate categories and cards per profile, and erasure as a file delete.
- **Add `profile_id` to every unique key on both platforms.** It rescopes every unique index, query and side effect on Android too. That is a product change of its own, outside this program's "additive migrations only" rule.

## Consequences

- iOS profile code is the common code Android already runs. Nothing profile-specific is written in Swift.
- Two profiles share one "Groceries" category, one card row and one rate per currency pair on iOS too, as they do on Android.
- Widget snapshots and AI tools read the one database with the selected profile, as on Android. Backups export every profile's data, as on Android: a `FULL` backup also carries the profile rows and restores on either platform, and `MASKED` and `ANONYMOUS` backups omit them.
