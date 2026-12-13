/**
 * The "set / move an opening balance" prompt, shared by the SMS import and
 * the backup restore.
 *
 * An opening balance is a dated checkpoint: the current figure is derived from
 * it plus the signed rows from that date on. Two situations are handled:
 *
 *  - an account has transactions but no opening (the phone app's HDFC case:
 *    nothing anchored the account, so it silently started at 0);
 *  - rows arrive from before an existing opening (importing SMS older than the
 *    backup's window). Moving the checkpoint back keeps the current figure
 *    identical when the new amount is back-solved:
 *        opening' = opening − Σ(signed rows before the opening)
 *    but the user is always asked first, and a balance the bank stated in an
 *    SMS wins over the back-solved figure because it is exact.
 */

import { addDays, parseDate, toISODate, todayISODate } from './dates.js';
import { formatMinor, minorToInput, parseAmount, toMinor } from './money.js';
import { signedMinor } from './models.js';
import { oldestTransactionDate } from './selectors.js';
import { html } from './ui.js';

/**
 * What to pre-fill for an account:
 * - `sms`: the bank stated a balance (exact at its date; counted from the next
 *   day, because that balance already includes the day's rows);
 * - `back-solved`: rows exist before the current opening, so the opening moves
 *   back to the oldest row without changing the derived current figure;
 * - `null`: nothing to suggest.
 * @returns {{ amountMinor: number, asOf: string, source: 'sms'|'back-solved' }|null}
 */
export function openingSuggestion(state, account, stated = null) {
  const statedDay = stated ? String(stated.asOf).slice(0, 10) : null;
  if (
    stated &&
    stated.currency === account.currency &&
    (!account.openingAsOf || statedDay < account.openingAsOf)
  ) {
    return {
      amountMinor: stated.amountMinor,
      asOf: toISODate(addDays(parseDate(statedDay), 1)),
      source: 'sms',
    };
  }
  if (account.openingBalanceMinor == null) return null;
  const before = state.transactions
    .filter(
      (tx) =>
        tx.accountId === account.id &&
        tx.currency === account.currency &&
        (!account.openingAsOf || tx.dateTime.slice(0, 10) < account.openingAsOf),
    )
    .sort((a, b) => a.dateTime.localeCompare(b.dateTime));
  if (!before.length) return null;
  const moved = before.reduce((sum, tx) => sum + signedMinor(tx), 0);
  return {
    amountMinor: account.openingBalanceMinor - moved,
    asOf: before[0].dateTime.slice(0, 10),
    source: 'back-solved',
  };
}

/**
 * Opens the sheet for accounts that need an opening balance, or whose opening
 * is older than their rows. [accountIds] restricts it (the accounts an import
 * touched); [statedBalances] is Map<accountId, { amountMinor, currency, asOf }>
 * from bank SMS in this import. [onDone] runs when the sheet closes.
 * Returns whether a sheet was opened.
 */
export function promptOpeningBalances(ctx, { accountIds = null, statedBalances = null, onDone = null } = {}) {
  const state = ctx.store.getState();
  const candidates = accountIds
    ? state.accounts.filter((account) => accountIds.includes(account.id))
    : state.accounts;
  const entries = [];
  for (const account of candidates) {
    const suggested = openingSuggestion(state, account, statedBalances?.get(account.id) ?? null);
    if (account.openingBalanceMinor == null) {
      if (!state.transactions.some((tx) => tx.accountId === account.id)) continue;
      entries.push({ account, suggested, reason: 'missing' });
    } else if (suggested) {
      entries.push({ account, suggested, reason: 'older' });
    }
  }
  if (!entries.length) {
    onDone?.();
    return false;
  }

  const oldest = (account) => oldestTransactionDate(state, account.id) || todayISODate();
  const dateValue = (entry) => entry.suggested?.asOf || oldest(entry.account);
  const amountValue = (entry) =>
    entry.suggested ? minorToInput(entry.suggested.amountMinor, entry.account.currency) : '';

  const explain = (entry) => {
    const { account, suggested, reason } = entry;
    if (suggested?.source === 'sms') {
      const stated = formatMinor(suggested.amountMinor, account.currency, {
        masked: state.settings.hideAmounts,
      });
      return reason === 'older'
        ? `A bank SMS states ${stated}, before the current opening. It is exact, so it is pre-filled (counted from ${suggested.asOf}).`
        : `A bank SMS states ${stated}. It is pre-filled as the opening, counted from ${suggested.asOf}.`;
    }
    if (suggested?.source === 'back-solved') {
      return `Rows start ${suggested.asOf}, before the opening. The pre-filled figure is back-calculated so the current balance does not change.`;
    }
    return `No opening is set: enter the balance this account had at the start of ${oldest(account)}.`;
  };

  ctx.openSheet({
    title: entries.some((entry) => entry.reason === 'older') ? 'Older rows found' : 'Set opening balance',
    formId: 'opening-balances',
    body: html`
      <p class="t-body-sm">
        An opening balance is the checkpoint the current figure is counted from. Fixing it updates
        everything after it at once.
      </p>
      ${entries.map(
        (entry) => html`<div class="field">
          <label>${entry.account.bankName} ••${entry.account.last4} (${entry.account.currency})</label>
          <div class="input-row">
            <input
              class="input"
              name="opening_${entry.account.id}"
              inputmode="decimal"
              value="${amountValue(entry)}"
              placeholder="Opening balance"
            />
            <input
              class="input"
              type="date"
              name="since_${entry.account.id}"
              value="${dateValue(entry)}"
              style="max-width:170px"
              aria-label="As of"
            />
          </div>
          <span class="t-label-sm">${explain(entry)}</span>
        </div>`,
      )}
      <p class="t-body-sm" style="margin-top:12px">
        If you skip this, the opening stays as it is and rows before it are left out of the
        account's balance (they still count in analytics).
      </p>
    `,
    actions: [
      { label: 'Keep as is', action: 'skip', variant: 'text' },
      { label: 'Save', action: 'save', variant: 'filled', submit: true },
    ],
    onAction: (action) => {
      if (action === 'skip') {
        ctx.closeOverlay();
        onDone?.();
      }
    },
    onSubmit: (form) => {
      const data = new FormData(form);
      let saved = 0;
      for (const { account } of entries) {
        const raw = String(data.get(`opening_${account.id}`) || '').trim();
        if (!raw) continue;
        const amount = parseAmount(raw);
        if (amount == null) continue;
        ctx.store.updateAccount(account.id, {
          openingBalanceMinor: toMinor(amount, account.currency),
          openingAsOf: String(data.get(`since_${account.id}`) || '') || oldest(account),
        });
        saved++;
      }
      ctx.closeOverlay();
      if (saved) ctx.toast(`Opening balance set for ${saved} account${saved === 1 ? '' : 's'}`);
      onDone?.();
    },
  });
  return true;
}
