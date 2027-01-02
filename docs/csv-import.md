# Importing transactions from a CSV

On Android, **Settings → Data Management → Import Transactions (CSV)** reads PennyWise's own CSV export, and any other CSV with the
same column names. Use it for a source PennyWise can't read by itself, such as a mobile money
statement: convert the statement to this layout, then import it.

| Column | Needed | What goes in it |
|---|---|---|
| `Date` | Yes | `YYYY-MM-DD` |
| `Type` | Yes | `Income`, `Expense`, `Transfer`, `Credit` or `Investment` |
| `Amount` | Yes | More than zero, with no sign, currency symbol or thousands commas. `Type` says which way the money went |
| `Time` | No | `HH:MM:SS`, 24-hour. Midnight when left out. Fill it in if the statement has it: see [duplicates](#duplicates) |
| `Merchant` | No | Who it was to or from |
| `Category` | No | Others when left out |
| `Currency` | No | Three-letter code. Your base currency when left out, so always fill it in for a wallet in another currency |
| `Bank` | No | The wallet's or bank's name, spelled the same on every row from that wallet or bank |
| `Account` | No | Last 4 digits, for a bank account |
| `Balance After` | No | The balance after this row |
| `Description` | No | A note. Put the transaction reference here, not in `Bank` or `Account`, or each row looks like a different wallet |

Columns can be in any order, and extra ones are ignored. Rows that can't be read are counted and
skipped.

The import adds transactions, not accounts: `Bank` labels them, and `Balance After` is kept on the
transaction. To track the wallet's balance, add the account by hand first and give the rows the same
`Bank` and `Account` as it.

## Duplicates

A row is skipped when the app already has a transaction with the same date, time, merchant, amount,
type, currency, bank and account, so importing the same file twice adds nothing the second time.
`Description` isn't compared: two payments that differ only in their reference count as one when they
come from different files. The time tells them apart. Repeated rows within one file are all kept.

## Example: a mobile money wallet

A wallet statement often has one signed amount, such as `+100.00` or `-10.50`. Split it into a
positive `Amount` and a `Type`:

```csv
Date,Merchant,Type,Amount,Currency,Bank,Balance After,Description
2026-12-23,CASH_IN,Income,100.00,GHS,Example wallet,125.00,example-01
2026-12-24,TRANSFER,Expense,10.50,GHS,Example wallet,114.50,example-02
```

This adds two transactions labelled "Example wallet": GHS 100.00 in and GHS 10.50 out, a net
change of GHS 89.50.
