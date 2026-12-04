---
status: proposed
---

# Each iOS profile is its own canonical database file

Android and iOS model local profiles differently.

- **Android** keeps every profile in one `PennyWiseDatabase`. `profiles` holds Long IDs (Personal is `ProfileEntity.PERSONAL_ID` = 1). `transactions.profile_id` is nullable: a transaction without one inherits the profile of its account, looked up by `bankName_accountLast4` in `account_balances` ([`ProfileFilters.kt`](../../app/src/main/java/com/pennywiseai/tracker/domain/model/ProfileFilters.kt)). `account_balances` and `recurring_transactions` carry `profile_id`. Categories, tags, cards, merchant mappings and exchange rates have no profile column.
- **iOS** keeps each profile in its own file. Personal is `Documents/pennywise_shared.db`, every other profile `Documents/pennywise_profile_<uuid>.db` ([`SharedDatabaseFactory.ios.kt`](../../shared/src/iosMain/kotlin/com/pennywiseai/shared/data/local/SharedDatabaseFactory.ios.kt)). The profile catalog, the active profile, the Shortcut destination profile and any pending erasure live in `UserDefaults` ([`LocalProfiles.swift`](../../iosApp/iosApp/App/LocalProfiles.swift)). Settings, Keychain items, receipts and notifications are keyed by the profile's string ID.

Android's schema has global unique keys. From `app/schemas/com.pennywiseai.tracker.data.database.PennyWiseDatabase/75.json`:

| Table | Unique index | Columns |
|---|---|---|
| `transactions` | `index_transactions_transaction_hash` | `transaction_hash` |
| `categories` | `index_categories_name` | `name` |
| `tags` | `index_tags_name` | `name` |
| `cards` | `index_cards_bank_name_card_last4` | `bank_name`, `card_last4` |
| `exchange_rates` | `index_exchange_rates_from_currency_to_currency` | `from_currency`, `to_currency` |
| `account_balances` | `index_account_balances_bank_name_account_last4_timestamp` | `bank_name`, `account_last4`, `timestamp` |
| `merchant_mappings`, `merchant_aliases` | primary key | `merchant_name` |

Two iOS profiles routinely share these values. The same bank message captured into two ledgers has the same hash. Both ledgers have a "Groceries" category. A card used for work and personal spending has the same bank and last four digits. Each profile can hold its own manual USD→INR rate.

## Decision

Each iOS profile stays in its own file, and every file is a complete canonical `PennyWiseDatabase` ([ADR-0005](0005-android-schema-is-canonical.md)).

- A file holds exactly one `profiles` row. Its Long ID is assigned by the iOS profile catalog and is stable for the profile's lifetime (Personal is 1). Every `profile_id` written in that file carries it. Today's first-run callback seeds both "Personal" and "Business" into every new file, so the iOS factory needs a callback that seeds only the file's own profile (spike S4 finding).
- The catalog moves to DataStore. It maps each Long ID to the legacy string ID (`personal` or a UUID), which keeps keying settings, Keychain items, receipts and notification identifiers.
- Shared repositories take a `LedgerScope`: a database handle plus a profile filter. Android passes its one database and the selected profile (or none for "All profiles"), including account inheritance. iOS passes the profile's file, whose rows all belong to it. No repository reads a global "current database".
- New canonical files get new names, so the one-time migration never writes over a legacy file. The names are fixed with the migrator.

### Pending erasure

Today iOS writes a `PendingLedgerErase` marker, fences the profile's scope, then deletes its data and side state, and resumes after a relaunch until it finishes. The canonical model keeps that order. Write the marker, close every `LedgerScope` on the file, delete the profile's receipts, scheduled notifications, webhook and relay state and Keychain items, then delete the file with its `-wal`, `-shm` and the `.lck` lock file Room 3 creates next to it. If the profile itself is kept, an empty canonical file replaces it. Then clear the marker. While the marker exists, nothing can open the profile: switching to it, Shortcuts, notification actions, AI Access and background work all refuse, and no Shortcut reports success. If an erasure is pending when the cutover runs, the migrator doesn't copy that profile's data. It carries the marker over, and the new app finishes the erasure.

### Shortcut destination profile

App Intents write to the catalog's Shortcut profile, which can differ from the profile open in the app. The intent opens a `LedgerScope` on the destination file and writes there through the same write gate the app uses. The open profile's scope, widgets and UI state don't change. Accounts, cards, categories and merchant mappings that the message creates exist only in the destination file. A notification for the saved transaction routes to the destination profile.

## Rejected alternatives

- **Merge all iOS profiles into one Android-style database.** Hashes, category and tag names, cards, FX pairs and merchant names collide on the indexes above, so the merge would drop or combine rows. Transactions without a `profile_id` would inherit through account keys that now exist in several profiles, so rows from one ledger could appear in another. Erasing one profile would become a multi-table delete that can't separate shared categories, cards or rates.
- **Add `profile_id` to every unique key on both platforms.** Possible later, but it rescopes every unique index, query, side effect and erasure path on Android too. It is its own product project, outside this program's "additive migrations only" rule.

## Consequences

- No unique key can collide across iOS profiles, and each profile's data stays in its own file, so erasure is a file delete plus keyed side state.
- iOS has no "All profiles" view across files. That matches today's iOS app.
- A fixture of two iOS profiles that overlap on row IDs, transaction hashes, category and tag names, card bank and last four, and FX pairs, with one pending erasure and a Shortcut destination different from the active profile, proves the model. It lives in `IosProfileFileIsolationTest` (`app/src/test/.../data/database/`, described in `docs/spikes/s4-room-common.md`, M0.5) and is reused by the migrator's fixtures. Merged into one file, that fixture's second profile loses its transaction, category and tag to `IGNORE`, and its card and exchange rate overwrite the first profile's.
- Code that today assumes one database (widget snapshot builders, AI tools, backup export) takes a `LedgerScope` as well.
