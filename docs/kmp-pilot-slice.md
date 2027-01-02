# KMP pilot slice: Categories

The first feature to go through the whole KMP path (database, repository, ViewModel, Compose screen, strings, backup, switch, iOS entry point) before any wide move ([ADR-0004](adr/0004-one-kmp-codebase-with-compose-multiplatform.md)). This is plan task M0.9; the slice itself is built in M3.4b. The pick is **Categories**: the list, the edit sheet, the icon and colour picker, and the one-level hierarchy, opened from Settings.

## What moves

| Layer | Android files today |
|---|---|
| Screen | `app/src/main/java/com/pennywiseai/tracker/presentation/categories/CategoriesScreen.kt` (336 lines) |
| ViewModel | `app/src/main/java/com/pennywiseai/tracker/presentation/categories/CategoriesViewModel.kt` (198 lines, `@HiltViewModel`) |
| Edit sheet | `app/src/main/java/com/pennywiseai/tracker/ui/components/CategoryEditDialog.kt` (a `PennyWiseFormSheet`) |
| Icon picker | `app/src/main/java/com/pennywiseai/tracker/ui/components/CategoryIconPicker.kt`, `app/src/main/java/com/pennywiseai/tracker/ui/icons/CategoryIconLibrary.kt` |
| Icons, colours, labels | `app/src/main/java/com/pennywiseai/tracker/ui/icons/CategoryMapping.kt` (`categoryLabel`) |
| Repository | `app/src/main/java/com/pennywiseai/tracker/data/repository/CategoryRepository.kt` |
| DAO and entity | `app/src/main/java/com/pennywiseai/tracker/data/database/dao/CategoryDao.kt`, `app/src/main/java/com/pennywiseai/tracker/data/database/entity/CategoryEntity.kt` |
| Route | `Categories` in `app/src/main/java/com/pennywiseai/tracker/navigation/PennyWiseDestinations.kt`, opened from the Categories tile in `app/src/main/java/com/pennywiseai/tracker/presentation/settings/SettingsScreen.kt` and from Settings search (`SettingsSearch.kt`) |

## Criteria

| Criterion | Met | Evidence |
|---|---|---|
| Reads and writes | Yes | The list reads `CategoryRepository.getAllCategories()`. Writes: create, update (with rename), delete (detaches children), hide/unhide (cascades to children). |
| At least one backup-serialized entity | Yes | `CategoryEntity` (table `categories`) is serialized as `categories` in `app/src/main/java/com/pennywiseai/tracker/data/backup/BackupModels.kt`. Every field has a default except `name` and `color`, which are required. |
| Localized strings | Yes | 40 keys used by the screen, ViewModel and sheet live in `app/src/main/res/values/strings_analytics.xml` (`categories_*`, `category_edit_*`), not in a categories file. The icon picker uses `strings_category_icons.xml`, and built-in category names come from `strings_categories.xml`. All three have 13 translations. |
| A sheet with fields | Yes | `CategoryEditDialog`: name field, income/expense choice, parent dropdown, icon and colour. |
| A switch | **No** | The categories UI has none. Income/expense is a `ConnectedChoiceRow`, and hide/unhide is an eye `IconButton` on each row. See below. |
| An iOS entry point | Yes | Legacy iOS opens `CategoriesScreen` from Settings → Data Management (`iosApp/iosApp/Screens/Settings/SettingsScreen.swift`, with `CategoriesScreen.swift` and `AddEditCategoryScreen.swift` beside it). In the iOS app rebuilt in place ([ADR-0012](adr/0012-rebuild-the-ios-app-in-place.md)), the umbrella framework registers the `Categories` route and a Settings row opens it. |

### The switch

Two options, in order of preference:

1. **Add a "Hidden" switch to the edit sheet**, bound to the existing `is_hidden` column through `PennyWiseSwitch`. The eye button stays. Android gains one row in the sheet, which is a visible change and needs maintainer approval. No schema or backup change.
2. **Leave the pilot without a switch.** Spike S1 already measures `UISwitch` in a 100-row lazy list, and the first Settings page that moves in the migration waves (`SettingsSwitchRow` in `SettingsScreen.kt`) proves `PennyWiseSwitch` in production.

Legacy iOS uses a `Toggle` for "Income category" in `AddEditCategoryScreen.swift`. The shared screen follows Android's choice row instead.

## Dependencies the slice pulls in

- **The whole database must already be in common code.** A rename isn't local: `CategoryDao.renameReferences` updates `transactions`, `transaction_splits`, `budget_categories`, `budget_category_month_snapshots`, `merchant_mappings`, `recurring_transactions` and `subscriptions`. `CategoryRepository.updateCategory` also renames rule references through `RuleRepository` and refreshes `BuiltinCategoryNames` (`data/mapper`). Those two move with the slice or sit behind a contract.
- **Date text written by SQL.** `renameReferences` sets `updated_at` with `strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime')`, which writes milliseconds. The common date converters must keep reading it ([ADR-0007](adr/0007-kotlinx-datetime-with-byte-identical-storage.md)).
- **Seeding.** Default categories come from `DefaultCategoryData` in `shared/`, used by `CategoryRepository`, `PennyWiseMigrations` and `di/DatabaseModule.kt`.
- **Android-only APIs.** `CategoryIconPicker` reads `LocalContext.current.resources` to search icon labels. That becomes compose resources.
- **Components from `ui/components`**: `PennyWiseFormSheet`, `ConnectedChoiceRow` (`ConnectedToggleGroup.kt`), `RoundedField`, `CustomTitleTopAppBar`, `CategoryAvatar`, `CategoryChip`, `cards/PennyWiseCardV2` and `cards/SectionHeaderV2`, plus the theme tokens.
- **Strings.** The converter must move keys out of `strings_analytics.xml` rather than move whole files, or split that file first, keeping the Crowdin translations.

The slice is done when the screen runs from commonMain on Android with no visible change (apart from the switch, if option 1 is approved), a backup round-trip keeps every category field, and a signed build of the rebuilt iOS app opens the same screen from Settings in light and dark, English and Arabic.
