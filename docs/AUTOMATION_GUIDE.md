# External automation guide

Autocent can create, edit, or delete transactions in the background through Android broadcast intents. You can trigger them from MacroDroid, Tasker, Automate, Termux, or ADB even when the app is closed.

Turn this on under Settings > Data & Backup > External Automation. Set a Secret Key if you want to block broadcasts from other apps.

## Target component and security

Send a broadcast intent to this component:

- Release build: `dev.autocent/com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver`
- Debug build: `dev.autocent.debug/com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver`

If you set a Secret Key, pass it as the `secret` extra (aliases: `api_key`, `key`).

Automation intents always write to your real database, even while Demo Mode is active. After a successful change, widgets, Financial Brain alerts, and budget threshold alerts refresh automatically.

## Supported actions

| Task | Action string | Effect |
| --- | --- | --- |
| CREATE | `com.pennywiseai.tracker.automation.action.CREATE` | Adds a transaction |
| EDIT | `com.pennywiseai.tracker.automation.action.EDIT` | Updates every transaction matching your filters |
| DELETE | `com.pennywiseai.tracker.automation.action.DELETE` | Moves matching transactions to Bin (or deletes permanently if `hard_delete=true`) |
| Generic | `com.pennywiseai.tracker.automation.action.TRANSACTION` | Set extra `task` or `action` to `CREATE`, `EDIT`, or `DELETE` |

## Extras reference

### CREATE

Required extras:
- `amount` (aliases: `value`, `amt`): positive decimal number, like `150.0` or `"150.00"`.
- `merchant` (aliases: `merchant_name`, `payee`, `title`): defaults to `"Transfer"` for transfers.
- `category` (alias: `category_name`): must already exist in Autocent and match the transaction type (defaults to `"Others"` for transfers).

Optional extras:
- `type` (alias: `transaction_type`): `EXPENSE` (default), `INCOME`, `TRANSFER`, `INVESTMENT`, or `CREDIT`.
- `bank` (alias: `bank_name`): for example `"HDFC Bank"` or `"Cash"`. Using `"Cash"` creates a Cash account if one does not exist.
- `account` (aliases: `account_number`, `account_last4`, `last4`): auto-resolved when a bank only has one account.
- `to_bank` and `to_account`: required for `TRANSFER`, paired with `from_bank` and `from_account` (or `bank` and `account`).
- `currency` (alias: `currency_code`): defaults to your base currency (such as `INR` or `USD`).
- `tags` (alias: `tag`): comma-separated existing tag names, such as `"NEEDS, Travel"`. Passing `NEEDS` or `WANTS` marks the tag as reviewed.
- `date` (aliases: `date_time`, `datetime`, `time`): accepts `"now"`, `"today"`, epoch ms or seconds, ISO-8601, `yyyy-MM-dd HH:mm:ss`, `dd-MM-yyyy HH:mm`, or `yyyy-MM-dd`.
- `notes` (aliases: `description`, `note`): transaction memo.
- `reference` (aliases: `ref`, `upi_ref`): UTR or reference ID.
- `is_recurring` (alias: `recurring`): `true` or `false`.
- `excluded_from_analytics` (alias: `exclude_analytics`): `true` or `false`.
- `lat` and `lng` (aliases: `latitude`, `longitude`, `long`, `lon`), plus optional `accuracy`: saves GPS coordinates on the transaction.

### Filters for EDIT and DELETE

Pass at least one filter. Multiple filters combine with AND.

`filter_id` (`id`), `filter_merchant` (`find_merchant`), `filter_type` (`find_type`), `filter_category` (`find_category`), `filter_amount` (`find_amount`), `filter_date_from` (`filter_from`), `filter_date_to` (`filter_to`), `filter_bank` (`find_bank`), `filter_account` (`find_account`), `filter_tag` (`find_tag`), `filter_reference` (`find_reference`).

### EDIT update extras

- Fields: `new_amount` (`amount`), `new_merchant` (`merchant`), `new_category` (`category`), `new_type` (`type`), `new_date` (`date`), `new_notes` (`notes`, `description`), `new_reference` (`reference`), `new_currency` (`currency`), `new_bank` (`bank`), `new_account` (`account`), `new_excluded_from_analytics` (`excluded_from_analytics`).
- Tags (must already exist): `new_tags` replaces all tags, `add_tags` appends, `remove_tags` removes.
- Location (manual transactions only): `new_latitude`/`lat`, `new_longitude`/`lng`, `new_accuracy`/`accuracy`, or `remove_location=true`.

### DELETE extras

- `hard_delete` (alias: `hardDelete`): `false` moves matches to Bin, `true` deletes permanently.

## Response broadcast

After each run, Autocent sends a broadcast with action `com.pennywiseai.tracker.automation.action.RESPONSE` (or your custom `response_action` extra):

| Extra | Type | Meaning |
| --- | --- | --- |
| `success` | Boolean | Whether the call succeeded |
| `action` | String | `CREATE`, `EDIT`, or `DELETE` |
| `affected_count` | Int | Rows created, updated, or deleted |
| `transaction_id` | Long | Created row ID (only on `CREATE`) |
| `error_message` | String | Failure reason or no-match message |

## Examples

### ADB or Termux: create an expense with tag and location
```bash
adb shell am broadcast \
  -n dev.autocent/com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver \
  -a com.pennywiseai.tracker.automation.action.CREATE \
  --es secret "my_secret" \
  --ed amount 140.0 \
  --es merchant "Blue Tokai Coffee" \
  --es category "Food & Dining" \
  --es tags "WANTS" \
  --es bank "Cash" \
  --ed lat 12.9716 \
  --ed lng 77.5946
```

### ADB or Termux: ATM withdrawal as a transfer
```bash
adb shell am broadcast \
  -n dev.autocent/com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver \
  -a com.pennywiseai.tracker.automation.action.CREATE \
  --es secret "my_secret" \
  --es type "TRANSFER" \
  --ed amount 2000.0 \
  --es from_bank "HDFC Bank" \
  --es to_bank "Cash"
```

### ADB or Termux: add a tag and note to matching rows
```bash
adb shell am broadcast \
  -n dev.autocent/com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver \
  -a com.pennywiseai.tracker.automation.action.EDIT \
  --es secret "my_secret" \
  --es filter_merchant "Uber" \
  --es filter_date_from "2026-12-01" \
  --es add_tags "Work" \
  --es new_notes "Client commute"
```

### ADB or Termux: move a transaction to Bin
```bash
adb shell am broadcast \
  -n dev.autocent/com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver \
  -a com.pennywiseai.tracker.automation.action.DELETE \
  --es secret "my_secret" \
  --el filter_id 1234
```

### MacroDroid (Send Intent action)
1. Set Target to `Broadcast`.
2. Set Action to `com.pennywiseai.tracker.automation.action.CREATE`.
3. Set Package to `dev.autocent` (or `dev.autocent.debug`).
4. Set Class to `com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver`.
5. Add extras (`amount`, `merchant`, `category`, `secret`, and any optional fields). Both string and numeric types work for amounts and coordinates.

### Tasker (System > Send Intent)
- Action: `com.pennywiseai.tracker.automation.action.CREATE`
- Package: `dev.autocent`
- Class: `com.pennywiseai.tracker.receiver.AutomationBroadcastReceiver`
- Target: `Broadcast Receiver`
- Extras: `secret:my_secret`, `amount:140.0`, `merchant:Chai Stall`, `category:Food & Dining`

## Common gotchas

If you installed the debug APK, swap `dev.autocent` for `dev.autocent.debug`.

Categories and tags must exist in Autocent before a broadcast references them, and the category must match the transaction type.

Transactions inside an active Freeze Period cannot be edited or deleted by automation intents.

If your automation app only supports string extras, `--es amount "140.00"` works the same as a numeric extra.
