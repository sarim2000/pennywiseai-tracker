package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.dao.BalanceSourceRow
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.math.BigDecimal

object BalanceCalculator {
    /**
     * Carries an account's type over when its balance row is rebuilt from a new
     * SMS/transaction. The single implementation every balance-rebuild call site
     * shares, so a type can't silently drop on one path while staying fixed on
     * another (#798).
     */
    fun preservedAccountType(existing: AccountBalanceEntity?): String? = existing?.accountType

    /**
     * Credit still available on a card. A card row stores the TOTAL limit (an SMS's
     * "avl limit" is saved as available + outstanding, #486) and the outstanding
     * as its balance, both in the row's currency, so available = limit − balance.
     * On the row an SMS reported a limit, this is exactly the bank's own figure.
     * Negative when the card is over its limit.
     */
    fun availableCredit(creditLimit: BigDecimal, outstanding: BigDecimal): BigDecimal =
        creditLimit - outstanding

    /**
     * `is_credit_card` for a balance row rebuilt from an SMS. An account with no
     * type yet (or typed CREDIT) is marked by a card SMS and an existing card stays
     * one. An account with a non-card type (set on Add Account, or changed in Edit
     * Account) keeps that type: a later card SMS must not undo the user's choice.
     * A LOAN is never a card; its balance is still handled as owed, through
     * [AccountBalanceEntity.isLiability]. (#792)
     */
    fun resolvedIsCreditCard(smsIsCard: Boolean, existing: AccountBalanceEntity?): Boolean {
        val wasCard = existing?.isCreditCard == true
        val type = existing?.accountType
        val hasNonCardType = type != null && !type.equals("CREDIT", ignoreCase = true)
        return if (hasNonCardType) wasCard && existing?.isLoan != true else smsIsCard || wasCard
    }

    /**
     * The balance an SMS states, or null when it isn't the account's figure. An
     * SMS the parser did not type CREDIT, carrying no credit limit, that lands on
     * a credit card (one the user marked Credit, say) states what is still
     * available, not what the card owes: taken as the balance, a ₹600 spend shows
     * ₹8,900 owed (#1697). Dropped, the owed moves by the amount, and the
     * transaction is stored without it so every reader of `balance_after` agrees.
     *
     * [smsType] is the parser's own type, not one a rule set. [isCreditCard] is
     * [resolvedIsCreditCard], which is false for a loan: a loan's stated balance
     * is what is owed and stays.
     */
    fun statedBalanceOf(
        statedBalance: BigDecimal?,
        smsType: TransactionType,
        hasCreditLimit: Boolean,
        isCreditCard: Boolean
    ): BigDecimal? =
        statedBalance.takeUnless { isCreditCard && smsType != TransactionType.CREDIT && !hasCreditLimit }

    /**
     * Accounts whose balance was never anchored to a real figure: every balance
     * row is a "TRANSACTION" row whose linked transaction stated no balance, so
     * the shown figure is just 0 ± every transaction since the first SMS (#982).
     *
     * Any other row anchors the account: an SMS that stated a balance (its
     * transaction's `balance_after` is set), a MANUAL / OPENING row (Update
     * Balance, statement import, manual accounts), a balance-notification SMS
     * (null source type), a CARD_LINK copy. A TRANSACTION row with no linked
     * transaction is ambiguous, so it counts as anchored too: a missed hint
     * beats nagging an account whose balance is right.
     *
     * Doesn't exclude liabilities; callers drop cards and loans themselves.
     */
    fun unanchoredAccounts(rows: List<BalanceSourceRow>): Set<Pair<String, String>> =
        rows.groupBy { it.bankName to it.accountLast4 }
            .filterValues { group -> group.all { it.sourceType == "TRANSACTION" && it.statedBalance == false } }
            .keys

    /**
     * Balance an account row should carry after a parsed SMS whose amount is in
     * [transactionCurrency] while the account is kept in [accountCurrency].
     *
     * A spend in another currency (USD on an INR card) can't be added to the
     * balance — that would sum across currencies, and the bank's own converted
     * figure only arrives with a later SMS. So it keeps the explicit balance the
     * SMS reports (that is the account's own figure), else the current balance.
     * Same-currency SMS go through [calculateNewBalance] unchanged. (#888)
     */
    fun balanceAfter(
        explicitBalance: BigDecimal?,
        isCreditCard: Boolean,
        transactionType: TransactionType,
        transactionAmount: BigDecimal,
        transactionCurrency: String,
        accountCurrency: String,
        currentBalance: BigDecimal?
    ): BigDecimal =
        if (transactionCurrency == accountCurrency) {
            calculateNewBalance(explicitBalance, isCreditCard, transactionType, transactionAmount, currentBalance)
        } else {
            explicitBalance ?: currentBalance ?: BigDecimal.ZERO
        }

    /**
     * The type [type] moves account [bankName] / [account] by when [txn] is written onto
     * that account's own balance row (an SMS's). A TRANSFER naming the account as its
     * source is EXPENSE, as its destination INCOME, the way [transferLegEffect] (or, for
     * a marked pair's leg, [ledgerType]) takes it back on a delete or edit (#1688). Sides
     * are matched by [namesLeg]. A transfer naming neither side, or both, stays
     * TRANSFER (no move): which way the money went isn't known. Any other type is
     * returned as it is.
     */
    fun ownLegType(type: TransactionType, txn: TransactionEntity, bankName: String, account: String): TransactionType {
        if (type != TransactionType.TRANSFER) return type
        val isFrom = namesLeg(txn, from = true, bankName, account)
        val isTo = namesLeg(txn, from = false, bankName, account)
        return when {
            isFrom && !isTo -> TransactionType.EXPENSE
            isTo && !isFrom -> TransactionType.INCOME
            else -> type
        }
    }

    /**
     * Whether [txn]'s source ([from]) or destination side is account [bankName] / [account].
     * A side with no bank (an SMS's far side, or any side of a row saved before #1742) is
     * matched on the last 4 alone, unless the SMS mapper stamped the other side as this very
     * account ([TransactionEntity.ownLegStamped]): then it is another account that shares the
     * last 4 (#1742). A row saved before that keeps the old reading, as a banked side there
     * (a merge, a rule, a link) says nothing about the bankless one.
     */
    fun namesLeg(txn: TransactionEntity, from: Boolean, bankName: String?, account: String): Boolean {
        val (side, sideBank) = if (from) txn.fromAccount to txn.fromBankName else txn.toAccount to txn.toBankName
        val (other, otherBank) = if (from) txn.toAccount to txn.toBankName else txn.fromAccount to txn.fromBankName
        if (side != account) return false
        if (sideBank != null) return sideBank == bankName
        return !(txn.ownLegStamped && other == account && otherBank != null && otherBank == bankName)
    }

    /**
     * Calculates the new account balance post-transaction.
     * For credit cards, balance represents outstanding debt.
     *
     * Throughout this object `isCreditCard` means "the balance is an amount
     * owed": pass [AccountBalanceEntity.isLiability], so loan accounts get the
     * credit-card rules (a payment lowers what's owed). (#792)
     */
    fun calculateNewBalance(
        explicitBalance: BigDecimal?,
        isCreditCard: Boolean,
        transactionType: TransactionType,
        transactionAmount: BigDecimal,
        currentBalance: BigDecimal?
    ): BigDecimal {
        val cur = currentBalance ?: BigDecimal.ZERO
        return when {
            explicitBalance != null -> explicitBalance
            isCreditCard -> {
                when (transactionType) {
                    TransactionType.INCOME -> {
                        // Refunds or repayments reduce outstanding debt
                        cur - transactionAmount
                    }
                    TransactionType.EXPENSE, TransactionType.INVESTMENT, TransactionType.CREDIT -> {
                        // Purchases or cash withdrawals increase outstanding debt
                        cur + transactionAmount
                    }
                    TransactionType.TRANSFER -> {
                        // Transfers between own accounts keep outstanding debt unchanged
                        // (Requires explicit balance or complex leg resolution to modify)
                        cur
                    }
                }
            }
            else -> {
                when (transactionType) {
                    TransactionType.INCOME -> cur + transactionAmount
                    TransactionType.EXPENSE, TransactionType.INVESTMENT -> cur - transactionAmount
                    TransactionType.TRANSFER, TransactionType.CREDIT -> {
                        // Transfers/credits on debit accounts do not change standard balance directly
                        cur
                    }
                }
            }
        }
    }

    /**
     * Signed delta a non-TRANSFER transaction applies to its own account's stored
     * balance. This is the single sign convention shared by manual add, edit and
     * delete (`AccountBalanceRepository`), so a revert can never disagree with the
     * apply that preceded it.
     *
     * Credit cards store outstanding owed, so spending raises the figure and
     * income (refund/repayment) lowers it. TRANSFER is zero here — transfers move
     * balances through their from/to legs ([transferLegEffect]), never through
     * the account the row happens to be filed under.
     *
     * Debit CREDIT differs from [calculateNewBalance] (which ignores it) on
     * purpose: ingestion can't hit that branch — a CREDIT-type SMS forces
     * isCreditCard=true — while the manual paths have always treated a CREDIT
     * row on a debit account as money out, and this preserves that.
     */
    fun signedBalanceEffect(
        isCreditCard: Boolean,
        transactionType: TransactionType,
        amount: BigDecimal
    ): BigDecimal = when (transactionType) {
        TransactionType.INCOME -> if (isCreditCard) amount.negate() else amount
        TransactionType.EXPENSE,
        TransactionType.CREDIT,
        TransactionType.INVESTMENT -> if (isCreditCard) amount else amount.negate()
        TransactionType.TRANSFER -> BigDecimal.ZERO
    }

    /**
     * Signed delta one TRANSFER leg applies to the leg's account. Money arriving
     * at a debit account raises its balance; arriving at a credit card it pays
     * down outstanding, so the sign flips.
     */
    fun transferLegEffect(
        isCreditCard: Boolean,
        incoming: Boolean,
        amount: BigDecimal
    ): BigDecimal {
        val debitEffect = if (incoming) amount else amount.negate()
        return if (isCreditCard) debitEffect.negate() else debitEffect
    }
}
