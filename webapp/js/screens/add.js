/** Add or edit a transaction. Route: #/add or #/edit/<id>. */

import { toISODateTime } from '../dates.js';
import { currencyCodes, currencyMeta, minorToInput, parseAmount, toMinor } from '../money.js';
import { TX_TYPES, TX_TYPE_KEYS } from '../models.js';
import { confirmDialog, field, html, originalSmsCard, raw, textInput } from '../ui.js';

/**
 * The known codes plus the row's own, so editing an imported row whose
 * currency isn't in our list (a bad code from the source data) can't silently
 * flip it to the first option on save.
 */
export function currencyOptions(current) {
  return [...new Set([...currencyCodes(), String(current || '').toUpperCase()].filter(Boolean))].sort();
}

export default {
  id: 'add',
  title: 'Add transaction',
  tab: 'transactions',
  header: 'push',

  render(ctx) {
    const state = ctx.store.getState();
    const editing = ctx.params[0] ? state.transactions.find((tx) => tx.id === ctx.params[0]) : null;
    const tx = editing;
    const currency = tx?.currency || state.settings.currency;
    const type = tx?.type || 'EXPENSE';
    const categories = state.categories;
    const dateTime = tx?.dateTime || toISODateTime(new Date());
    const title = editing ? 'Edit transaction' : 'Add transaction';

    return html`
      <div class="amount-hero">
        <div class="amount-input-wrap">
          <span class="currency-symbol" id="currency-symbol">${currencyMeta(currency).symbol}</span>
          <input
            id="amount-input"
            name="amount"
            form="tx-form"
            inputmode="decimal"
            autocomplete="off"
            placeholder="0"
            value="${tx ? minorToInput(tx.amountMinor, tx.currency) : ''}"
            aria-label="Amount"
          />
        </div>
        <div class="t-body-sm" style="margin-top:4px">${title}</div>
      </div>

      <form id="tx-form" data-form="transaction" data-id="${tx?.id || ''}">
        <div class="segmented" role="radiogroup" aria-label="Transaction type">
          ${TX_TYPE_KEYS.map(
            (key) => html`<label class="seg-option" style="flex:1 0 auto">
              <input type="radio" name="type" value="${key}" ${key === type ? raw('checked') : ''} hidden />
              <span>${TX_TYPES[key].label}</span>
            </label>`,
          )}
        </div>

        <div class="field">
          <label for="currency">Currency</label>
          <select class="select" id="currency" name="currency">
            ${currencyOptions(currency).map((code) => html`<option value="${code}" ${code === currency ? raw('selected') : ''}>${code}</option>`)}
          </select>
        </div>

        ${field({ label: 'Merchant', control: textInput({ name: 'merchant', value: tx?.merchant || '', placeholder: 'e.g. Swiggy, Salary, Landlord' }) })}

        <div class="field">
          <label>Category</label>
          <div class="category-grid">
            ${categories.map(
              (cat) => html`<label class="cat-chip">
                <input type="radio" name="category" value="${cat.name}" ${cat.name === (tx?.category || 'Others') ? raw('checked') : ''} hidden />
                <span>${cat.emoji} ${cat.name}</span>
              </label>`,
            )}
          </div>
        </div>

        <div class="field">
          <label for="dateTime">Date & time</label>
          <input class="input" id="dateTime" type="datetime-local" name="dateTime" value="${dateTime}" />
        </div>

        ${state.accounts.length
          ? html`<div class="field">
              <label for="account">Account</label>
              <select class="select" id="account" name="accountId">
                <option value="">No account</option>
                ${state.accounts.map(
                  (account) => html`<option value="${account.id}" ${account.id === tx?.accountId ? raw('selected') : ''}>${account.bankName} ••${account.last4} (${account.currency})</option>`,
                )}
              </select>
            </div>`
          : ''}

        ${field({
          label: 'Note',
          control: html`<textarea class="textarea" name="note" placeholder="What was this for?">${tx?.note || ''}</textarea>`,
        })}

        ${field({
          label: 'Tags',
          control: textInput({ name: 'tags', value: (tx?.tags || []).join(', '), placeholder: 'work, trip, family' }),
          hint: 'Separate tags with commas.',
        })}

        ${originalSmsCard(tx, { masked: state.settings.hideAmounts })}

        <label class="row" style="margin-top:16px;gap:12px;cursor:pointer">
          <input type="checkbox" name="reimbursable" ${tx?.reimbursable ? raw('checked') : ''} />
          <span class="t-body-md">Reimbursable expense</span>
        </label>

        <div class="row" style="margin-top:24px;gap:8px">
          <button type="button" class="btn btn-text" data-action="cancel">Cancel</button>
          <span class="grow"></span>
          ${editing ? html`<button type="button" class="btn btn-danger" data-action="delete">Delete</button>` : ''}
          <button type="submit" class="btn btn-filled">${editing ? 'Save changes' : 'Add transaction'}</button>
        </div>
      </form>
    `;
  },

  mount(ctx) {
    const select = document.getElementById('currency');
    const symbol = document.getElementById('currency-symbol');
    if (select && symbol) {
      select.addEventListener('change', () => {
        symbol.textContent = currencyMeta(select.value).symbol;
      });
    }
  },

  actions: {
    cancel: (el, event, ctx) => ctx.back(),
    delete: (el, event, ctx) => {
      const id = document.querySelector('#tx-form')?.dataset.id;
      if (!id) return;
      confirmDialog({
        title: 'Delete transaction?',
        message: 'This cannot be undone.',
        confirmLabel: 'Delete',
        onConfirm: () => {
          ctx.store.deleteTransaction(id);
          ctx.toast('Transaction deleted');
          ctx.navigate('transactions');
        },
      });
    },
  },

  forms: {
    transaction: (form, ctx) => {
      const data = new FormData(form);
      const amount = parseAmount(data.get('amount'));
      if (amount == null || amount <= 0) {
        ctx.toast('Enter an amount greater than zero');
        document.getElementById('amount-input')?.focus();
        return;
      }
      const currency = String(data.get('currency') || ctx.store.getState().settings.currency);
      let category = String(data.get('category') || '');
      const type = String(data.get('type') || 'EXPENSE');
      if (type === 'TRANSFER') category = 'Transfer';
      if (type === 'INVESTMENT') category = 'Investments';
      const input = {
        amountMinor: toMinor(amount, currency),
        currency,
        type,
        merchant: data.get('merchant'),
        category,
        dateTime: data.get('dateTime') || toISODateTime(new Date()),
        accountId: data.get('accountId') || null,
        note: data.get('note'),
        tags: data.get('tags'),
        reimbursable: data.get('reimbursable') === 'on',
      };
      const id = form.dataset.id;
      try {
        if (id) {
          ctx.store.updateTransaction(id, input);
          ctx.toast('Transaction updated');
          ctx.navigate(`transaction/${id}`);
        } else {
          const tx = ctx.store.addTransaction(input);
          ctx.toast('Transaction added');
          ctx.navigate(`transaction/${tx.id}`);
        }
      } catch (error) {
        ctx.toast(error.message || 'Could not save the transaction');
      }
    },
  },
};
