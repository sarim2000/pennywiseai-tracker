# Importing transactions from a CSV

**Settings → Import Transactions (CSV)** reads PennyWise's own CSV export, and any other CSV with the
same column names. Use it for a source PennyWise can't read by itself, such as a mobile money
statement: convert the statement to this layout, then import it.

| Column | Needed | What goes in it |
|---|---|---|
| `Date` | Yes | `YYYY-MM-DD` |
| `Type` | Yes | `Income`, `Expense`, `Transfer`, `Credit` or `Investment` |
| `Amount` | Yes | More than zero, with no sign, currency symbol or thousands commas. `Type` says which way the money went |
| `Time` | No | `HH:MM:SS`, 24-hour. Midnight when left out |
| `Merchant` | No | Who it was to or from |
| `Category` | No | Others when left out |
| `Currency` | No | Three-letter code. Your base currency when left out, so always fill it in for a wallet in another currency |
| `Bank` | No | The wallet's or bank's name, **the same on every row** |
| `Account` | No | Last 4 digits, for a bank account |
| `Balance After` | No | The balance after this row |
| `Description` | No | A note. Put the transaction reference here, not in `Bank` or `Account`, or each row becomes its own account |

Columns can be in any order, and extra ones are ignored. Rows that can't be read are counted and
skipped. Importing the same file again skips the rows already in the app.

## Example: a mobile money wallet

A wallet statement often has one signed amount, such as `+100.00` or `-10.50`. Split it into a
positive `Amount` and a `Type`:

```csv
Date,Merchant,Type,Amount,Currency,Bank,Balance After,Description
2026-12-23,CASH_IN,Income,100.00,GHS,Example wallet,125.00,example-01
2026-12-24,TRANSFER,Expense,10.50,GHS,Example wallet,114.50,example-02
```

This adds two transactions to one account, "Example wallet": GHS 100.00 in and GHS 10.50 out, a net
change of GHS 89.50.
