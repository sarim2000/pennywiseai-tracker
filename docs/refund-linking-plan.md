# Linking money back to purchases — plan

Status: **agreed, ready to build**. No code changed yet. Upstream request:
sarim2000/pennywiseai-tracker#1525 (labelled `later`, no maintainer reply yet).

## Goal
Link one or more incoming transactions to the purchase they pay back:
1. A card purchase refunded by the merchant, in full or in parts.
2. A purchase paid for friends, who pay their share back in cash or by transfer to any
   of the user's accounts.

Reimbursable expenses (#1389 / #1455) become part of this feature, so the app has one
way to say "this money came back for that purchase", not two with opposite effects on
totals.

## How it works today
| Mechanism | Stored as | Effect on totals | After this change |
|---|---|---|---|
| **Category refund** | INCOME + `budget_impact_type = DEDUCT_SPENT` + `budget_category` | Comes off spending in the month it arrives (category, account, day, merchant). About 15 surfaces check it. SMS never sets it. | **Unchanged** for unlinked refunds. Linking one moves it to the new rule. |
| **Reimbursement** (#1389) | `reimbursement_status` + `reimbursed_by_id` | A label only; totals unchanged | **Merged** into links (see 3) |
| **Split bill** (#346) | `loan_shares` + `lent_shares_total` | Counts only your share | **Unchanged** |

## Agreed: rules

### 1. Counting: the purchase's month, everywhere (option C)
A linked payment comes off **the purchase itself**:
- the purchase counts `amount − refunded_total`;
- the linked part of the payment counts **nothing** (not income, not a category refund).

This goes into `countedAmount()` / `forTotals()` (`data/ledger/TransactionFilters.kt`),
the one rule behind Home, Analytics, budgets, rollover, widgets, chat/AI and webhooks.
It works the same way `lent_shares_total` does for split bills. **Account balances don't
change:** the payment stays INCOME on its own account.

Accepted effects:
- Linking can change a past month, in Analytics and in budgets.
- Rollover is recalculated live and looks back one period (`BudgetRollover`). A link to
  **last** month's purchase also changes this month's carry. An older one changes only
  its own month.
- Saved monthly budget records (`BudgetMonthSnapshotEntity`) store limits, not spending,
  so they don't go stale.
- An over-budget alert that was already sent stays sent.
- Linking an existing category refund moves it from the month it arrived to the
  purchase's month. This only happens when the user links it.

Rejected: **A**, the month it arrives everywhere (today), and **B**, budgets in the month
it arrives and Analytics in the purchase's month. B makes the two screens disagree
about the same month.

### 2. Links
- **Many-to-many,** with an amount on each link. Several payments can be linked to one
  purchase, and one payment can be shared across several purchases.
- **Same currency only.**
- **Limits:** a purchase's links can't add up to more than its amount, and a payment's
  links can't add up to more than its amount.
- **Any part of a payment that isn't linked stays ordinary income**, like extra
  repayment on a loan (#831).
- **Linking clears the payment's `budget_impact_type` / `budget_category`**, so a
  category refund isn't counted twice.
- **No link without a transaction behind it.** Cash is entered as an INCOME row (in a
  Cash wallet or any account) and linked like any other payment.

### 3. Reimbursements merged in
- `PENDING` stays and means **"Waiting to be paid back"**: it shows on a purchase that
  still has something left to come back.
- **Migration:** each expense with `reimbursed_by_id` gets link rows. For each payment,
  its expenses are handled oldest first, each taking
  `min(expense amount, what's left of the payment)`. Then `reimbursed_by_id` is set to
  null on each expense that got a link. An expense that gets none (the payment ran out,
  another currency, a split, loan or goal) keeps its `REIMBURSED` mark and pointer, so it
  still shows which payment paid it. The column stays, since dropping it needs a table
  rebuild, but nothing writes it any more.
- **`REIMBURSED` with no payment** (paid back outside the app) has no link. It shows as
  "Paid back · no payment linked", doesn't change totals, and can still be linked later.
- **Visible change:** expenses already linked to the payment that paid them back, and
  those payments, drop out of totals once. Earlier months show less spending and less
  income. Release notes must say so.
- The "Reimbursable expenses still count as spending" note goes away (see UI).

### 4. Which rows can be linked
- **Purchase:** `EXPENSE` or `CREDIT`, not deleted.
- **Payment:** `INCOME`, not deleted, same currency, with something still free. That
  covers merchant refunds, friends' transfers, cash entered by hand, existing category
  refunds, and cashback the user links by hand (cashback stays income by default).
- **Blocked purchases:** split with people (`lent_shares_total` / `loan_shares`), linked
  to a loan (`loan_id`), linked to a goal.
- **Blocked payments:** a loan repayment (`loan_id`), one side of a paired transfer
  (`transfer_pair_id`), put toward a goal.
- **Once linked:** neither row can be split, made a loan or transfer, or put toward a
  goal, and a linked payment can't take a budget impact again. Unlink first.
- **Excluded from analytics:** a purchase that is excluded can be linked, with **no
  effect on spending**. It counts 0, and so does its linked payment. The limits still
  apply to the purchase's full amount.
- **Split across categories** (`transaction_splits`): allowed. Each category's part
  shrinks in proportion (existing `TransactionWithSplits.forTotals()`).

### 5. Card bill
A payment linked to a purchase isn't counted as a payment of the card's bill. Add a
check for the link to `CardBill.isPurchaseCredit`.

### 6. Links stay correct when rows change
- **Hard delete:** `ON DELETE CASCADE` on both foreign keys, then the other side's totals
  are synced again.
- **Soft delete** (`is_deleted = 1`): link rows stay, but syncing counts only links
  whose rows are both live. Deleting or restoring either row syncs the other.
- **Duplicate merge** (`TransactionDao.softDeleteDuplicate`): links move to the row that is
  kept. If the kept row already has a link with the same other row, the duplicate's link
  is dropped. Then both sides are synced. This replaces the current
  `copyReimbursementIfUnset` / `repointReimbursedBy` step for links; the `PENDING` copy stays.
- **Rebuild from SMS** (`getRebuildableSmsTransactions`): rows on either side of a link
  are kept. This replaces the `reimbursed_by_id` clause.
- **Edits:** refused, with **"Unlink money back first"**, when:
  - a purchase's amount would go below its linked total, or a payment's below its
    linked total;
  - the currency changes, or the type moves out of the allowed types, while links exist.

## Agreed: UI
Small changes only: the existing Reimbursement section, its sheet, the list rows and
the Reimbursements screen are reworked. No new screens.

| # | Where | Change |
|---|---|---|
| 1 | **Name** | "Paid back". It reuses the existing "Waiting to be paid back" and "What paid it back?" strings. |
| 2 | **Purchase menu** | "Mark as reimbursable" → **"Link money back"**, which opens the sheet. Linking starts from the purchase only. |
| 3 | **Purchase detail, section under the receipt** | "Reimbursement" → **"Paid back · 450 of 1,000"**: one row per linked payment (merchant, date, +amount, × to unlink; tapping opens it), then a "Link money back" row while something is left. A waiting purchase with nothing linked yet keeps today's "Waiting to be paid back" row. |
| 4 | **"What paid it back?" sheet** | Same candidates as today (INCOME in the purchase's currency since its day), plus the rules in 4. **Circle checkboxes,** several at once, no amount to type. Each ticked payment takes `min(what's free on it, what's left on the purchase)`, in the order ticked. One that only partly fits shows "uses 700 of 900". Once nothing is left, unticked rows grey out with "Nothing left to pay back". **Payments with nothing free are hidden.** First row: **"Not back yet"** (marks the purchase waiting), replacing "No linked payment". Footer: "450 of 1,000 · 550 left", the **Link** button and, when the purchase's month differs from a payment's, "Moves 450 to November's spending". |
| 5 | **Detail of the money received** | "Pays back" keeps its list of purchases, now with the amount linked to each, plus "X not linked, counts as income" when some is left. |
| 6 | **List rows: purchase** | The old amount **struck through in grey**, with a chip **"↩ EGP 550 after refunds"** under it ("EGP 0 after refunds" when fully paid back), like the share chip in the screenshot of 2026-12-08. The "Reimbursable" / "Reimbursed" tags go. A waiting purchase with nothing linked shows the tag **"Waiting to be paid back"**. |
| 7 | **List rows: money received** | The tag stays **"Refund"**, for linked payments and category refunds alike. The amount is unchanged. |
| 8 | **Settings → Planning → Reimbursements** | Renamed **"Paid back"**. Top figure: what's still to come back, per currency. Sections: Waiting (with "450 of 1,000") and Paid back. The note becomes "What's paid back comes off the purchase's spending, in its month." |
| 9 | **Trip / group menu** | "Mark all as reimbursable" → "Mark all as waiting to be paid back". Marking still doesn't change totals. |
| 10 | **Unchanged** | Add/Edit "Budget impact: Refund / Extra budget", "What was this? → Refund", Home, Analytics, Budgets, widgets (new numbers, same layout), category drill-downs, delete dialogs. |

Split bills keep today's Android row ("Split of …"). Moving them to the same chip is a
possible follow-up, not part of this change.

Strings:
- Reuse existing keys where the meaning stays the same.
- Changed English strings need the 13 other locales updated in the same PR (`values-*`).

## Data model
Schema 75 → 76.

```
refund_links
  id            INTEGER PK
  purchase_id   INTEGER NOT NULL → transactions.id ON DELETE CASCADE
  refund_id     INTEGER NOT NULL → transactions.id ON DELETE CASCADE
  amount        TEXT    NOT NULL   (BigDecimal, purchase's currency)
  created_at    TEXT    NOT NULL
  UNIQUE (purchase_id, refund_id); INDEX (refund_id)

transactions
  + refunded_total       TEXT NULL DEFAULT NULL   -- on a purchase: sum of its live links
  + refund_linked_total  TEXT NULL DEFAULT NULL   -- on a payment: sum of its live links
```

- `countedAmount()` subtracts `refunded_total` and `refund_linked_total`, floored at zero
  as it is today.
- A repository `syncRefundTotals(id)` recalculates both columns from the live links, the
  same way `syncLentSharesTotal` does.
- **Migration** `MIGRATION_75_76`: `CREATE TABLE` plus two `ADD COLUMN`s, then the
  `reimbursed_by_id` → links conversion (section 3) and a recalculation of the totals.
  The SQL must run on SQLite 3.18: no window functions, no `UPDATE … FROM`, no
  `HAVING` without `GROUP BY`. If plain SQL can't do the oldest-first allocation, it is
  done in Kotlin inside the migration.

## Backup
- New `refundLinks` list in `BackupModels.kt`. It and every field in it have defaults
  (`BackupSchemaGuardTest`). The two new transaction fields default to null.
- **Restore** inserts links after all rows, remapping both ids through the old → local id
  map, as `reimbursementLinks` does. A link whose row didn't restore is dropped. MERGE is
  idempotent through the unique index. Totals are recalculated after the links are in.
- **Old backups** that carry `reimbursedById` are converted to links on restore, with
  the same oldest-first rule as the migration. This must keep working from now on.
- `docs/backup-format.md` documents the new list and the conversion.
- **Known gap:** the shared reader iOS uses still reads `reimbursedById`. Android backups
  made after this change carry links instead, so iOS loses those links until it reads
  `refundLinks`. Follow-up.

## Out of scope
Same-day reversals / released holds, chargebacks, suggesting links from SMS, links with
no transaction, editing a link's amount afterwards, linking from the payment's side,
split-bill row styling, iOS.

## Build order (one concern per commit, each compiles)
1. `feat(db)`: `refund_links` table, the two columns, `MIGRATION_75_76` with the
   reimbursement conversion, DAO (link, unlink, sync, candidates with free amount).
   Exported schema 76. Migration test from 75.
2. `feat(backup)`: `refundLinks` in the backup models, exporter, importer remap, old
   `reimbursedById` conversion, guard test, `docs/backup-format.md`.
3. `feat(ledger)`: `countedAmount()` subtracts both totals; `CardBill`; delete, restore,
   duplicate merge and rebuild-from-SMS keep links correct; the repository enforces the
   rules in sections 2, 4 and 6 (linking clears budget impact).
4. `feat(transactions)`: the UI in table rows 2 to 9, edits refused while linked,
   strings in all locales.
5. Tests throughout; see Verification.

## Verification
- **Unit tests:**
  - `countedAmount()` with links: full, partial, many-to-many, excluded purchase,
    split categories, payment with a remainder;
  - the limits and the rules about which rows can be linked;
  - the sheet's oldest-first fill and the "uses X of Y" case;
  - rollover across months;
  - migration allocation;
  - backup round trip, remap, and an old backup with `reimbursedById`;
  - delete, restore, duplicate merge and rebuild-from-SMS.
- `./init.sh app`.
- Old-Android update check on the `Api26_Migration` AVD (`docs/database-migrations.md`).
- On-device check of the sheet, detail sections, list rows and the Paid back screen, in
  light, dark and Arabic (**emulator-verify**).
