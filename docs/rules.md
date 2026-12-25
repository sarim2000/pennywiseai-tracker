# Smart Rules Engine

Rules let you auto-categorize, modify, or block transactions based on configurable **conditions**. A rule consists of one or more "When" conditions and a "Then" action.

**Available condition fields** (the Field column is the name used in rule JSON):

| Field | Description | Example value | Operators in the app |
|---|---|---|---|
| `AMOUNT` | Transaction amount | `200` | `<`, `>`, `=` |
| `TYPE` | `INCOME`, `EXPENSE`, `CREDIT`, `TRANSFER` or `INVESTMENT` | `EXPENSE` | `is`, `is not` |
| `CATEGORY` | Assigned category | `Food & Dining` | `contains`, `equals`, `starts with` |
| `MERCHANT` | Merchant/vendor name | `Amazon` | `contains`, `equals`, `starts with` |
| `NARRATION` | Transaction description | `Monthly rent` | `contains`, `equals`, `starts with` (rule files only; the editor doesn't offer it) |
| `SMS_TEXT` | Raw SMS body | `OTP` | `contains`, `equals`, `starts with` |
| `BANK_NAME` | Bank name from SMS | `HDFC Bank` | `contains`, `equals`, `starts with` |
| `TRANSACTION_TIME` | Time of day (`HH:mm`) | `09:00` | `before`, `after`, `at or after`, `at or before`, `exactly at` |
| `TRANSACTION_HOUR` | Hour of day (0-23) | `9` | `is`, `before`, `after` |
| `TRANSACTION_DAY_OF_WEEK` | Day (1=Mon .. 7=Sun) | `1` | `is`, `is any of`, `is not` |
| `TRANSACTION_DAY_OF_MONTH` | Day of month (1-31) | `15` | `is`, `is any of`, `before`, `after` |
| `TRANSACTION_DATE` | Transaction date (`yyyy-MM-dd`) | `2026-03-21` | `is`, `before`, `after` |
| **`ACCOUNT`** | **Bank account composite** | Select from picker | `is`, `is not` |

**Operator names in rule JSON:**

| In the app | In JSON |
|---|---|
| `=`, `is`, `equals`, `exactly at` | `EQUALS` |
| `is not` | `NOT_EQUALS` |
| `contains` | `CONTAINS` |
| `starts with` | `STARTS_WITH` |
| `<`, `before` | `LESS_THAN` |
| `>`, `after` | `GREATER_THAN` |
| `at or before` | `LESS_THAN_OR_EQUAL` |
| `at or after` | `GREATER_THAN_OR_EQUAL` |
| `is any of` | `IN` (comma-separated values, e.g. `"1,6,7"`) |

**Account condition (ACCOUNT)** — Restricts the rule to transactions from a specific bank account. The value is stored as a `BankName||Last4` composite key (e.g. `HDFC Bank||1234`). When selected, the UI shows an account picker populated from your tracked accounts. Only `EQUALS` and `NOT_EQUALS` operators are available.

Conditions can be combined with **AND** / **OR** logic, and multiple conditions per rule are supported.

**Available actions:**
- **Set** — Override a field (category, merchant, type, description, account)
- **Append / Prepend** — Add text to a field (merchant, description)
- **Clear** — Remove a field value
- **Add tag / Remove tag** — Tag or untag the transaction
- **Exclude from analytics** — Keep the transaction in history and balances but count it in no total
- **Block** — Prevent the transaction from being saved

**Account action (BANK_NAME)** — Moves the transaction to an account picked from your tracked accounts. The value is the same `BankName||Last4` key as the ACCOUNT condition, and the rule sets the bank name and account number together. A rule saved before the picker holds a plain bank name (e.g. `HDFC Bank`); it still works and sets the bank name only. One leg of a linked transfer pair is not moved. On a new non-card SMS, either kind moves the balance with the row: the account it lands on moves by the amount, and the SMS's reported balance, which is the source account's, is dropped. A manual account (a Cash wallet) is recomputed from its rows instead. For an old plain-name rule that means a balance row under that name and the SMS's account number, an account you may not track, so pick an account to fix such a rule. A card SMS keeps its balance on the issuing card (or the account that card is linked to), wherever the rule files the row.

**JSON format.** Rule export files, and the `list_rules` answer of [AI access](ai-access.md) (Pro, only while an AI session you started is on), wrap rules in a versioned envelope:

```json
{
  "version": 1,
  "rules": [
    {
      "name": "Large HDFC spends are food",
      "description": null,
      "priority": 100,
      "conditions": [
        {"field": "ACCOUNT", "operator": "EQUALS", "value": "HDFC Bank||1234", "logicalOperator": "AND"},
        {"field": "AMOUNT", "operator": "GREATER_THAN", "value": "500", "logicalOperator": "AND"}
      ],
      "actions": [
        {"field": "CATEGORY", "actionType": "SET", "value": "Food & Dining"}
      ],
      "isActive": true
    }
  ]
}
```

Action types in JSON: `SET`, `APPEND`, `PREPEND`, `CLEAR`, `ADD_TAG`, `REMOVE_TAG`, `BLOCK`.

**Exclude from analytics** is `{"field": "EXCLUDE_FROM_ANALYTICS", "actionType": "SET", "value": ""}`.
It turns on the same switch as a transaction's own **Exclude from analytics**, and never turns it off.
Pair it with a category to keep family money or other non-earnings out of income, e.g. *merchant contains Amma →
set category to Family, and exclude from analytics*. The iPhone app doesn't read this action yet; it skips the rule
when it imports an Android backup and says so.

On iPhone, **Skip matching transaction messages** writes Android’s single
`BLOCK` action with `field` set to `CATEGORY` and an empty `value`.
The iPhone rule editor supports merchant, bank, category, transaction type,
amount, date, time, hour, ISO weekday and day of month conditions. Time is
entered as a 24-hour clock. Weekday 1 is Monday and 7 is Sunday. A block skips
the captured transaction and any balance reported with it.

The iPhone also supports local `ACCOUNT` conditions with `EQUALS` or
`NOT_EQUALS`. The picker uses tracked accounts in the current ledger and
exports the same `BankName||Last4` value as Android. A rule compares the whole
bank name, ignoring case, and four account digits. SMS account redirects use
the saved destination. An explicitly named statement account, a selected
spreadsheet account, or a known pair on a saved row can match. Missing or
partial suffixes, generic statement bank labels, wallet tokens and AI-derived
SMS identities satisfy neither comparison. Account criteria stay out of AI
relay rule listings and proposals.

The iPhone editor and local rule files also support `NARRATION` and
`SMS_TEXT` with contains, equals and starts with. Description uses a stored
note or the description supplied by the statement. The app's generated AI
review marker is ignored. SMS text can match the original body during a bank
message import. It is unavailable to statement and history matching.
The criteria stay in your local rule configuration and the rule files or
backups you choose to export. Both fields stay out of AI relay listings and
proposals.

Date and clock matching use the transaction's interpreted civil date and time.
GPay, PhonePe and Paytm statement rows preserve their India Standard Time
clock when the file supplies one. Slice and ICICI rows preserve only the
statement date. CSV and XLSX preserve the local date and any explicit clock,
including a fractional spreadsheet serial. A manually chosen or changed
transaction time uses the device's zone at that edit. Bank messages use the
recorded capture date, since the automation's time is not the bank's clock.
Rows saved before time provenance was available use the stored ledger date
in the current device zone. Time and hour conditions cannot match a row that
has only a date. Local rule history and statement confirmation use the same
calendar evidence as the preview.

On iPhone, **Smart Rules → Rule History** shows the rule name, the time it ran,
and whether it changed the category, transaction type, or both. Counts reflect
the latest 500 recorded applications in the current profile. The history view
shows up to 50, and a rule's menu opens its own recent applications. History
records saved bank messages, committed statement rows, and confirmed past
transaction changes. It stays on the iPhone and clears when you replace the
ledger from a backup. Deleting a transaction or rule removes its entries.
