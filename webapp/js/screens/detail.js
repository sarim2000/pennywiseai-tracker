/** Transaction detail: the full receipt, with edit / duplicate / delete. */

import { formatDateTime } from '../dates.js';
import { TX_TYPES } from '../models.js';
import { confirmDialog, html, originalSmsCard, raw, txAmount } from '../ui.js';
import { icon } from '../icons.js';

export default {
  id: 'transaction',
  title: 'Transaction',
  tab: 'transactions',
  header: 'push',

  render(ctx) {
    const state = ctx.store.getState();
    const tx = state.transactions.find((row) => row.id === ctx.params[0]);
    if (!tx) {
      return html`<div class="empty-state">
        <div class="empty-glyph">${raw(icon('alert', { size: 30 }))}</div>
        <h3>Transaction not found</h3>
        <p>It may have been deleted.</p>
        <button class="btn btn-tonal btn-sm" data-action="go-back">Back to transactions</button>
      </div>`;
    }
    const masked = state.settings.hideAmounts;
    const account = state.accounts.find((a) => a.id === tx.accountId);
    const goal = state.goals.find((g) => g.id === tx.goalId);
    const bill = state.bills.find((b) => b.id === tx.billId);

    const row = (label, value) =>
      value == null || value === ''
        ? ''
        : html`<div class="detail-row"><span class="k">${label}</span><span class="v">${value}</span></div>`;

    return html`
      <div class="detail-hero">
        <span class="detail-avatar avatar-${tx.type === 'INCOME' ? 'income' : tx.type === 'TRANSFER' ? 'transfer' : tx.type === 'INVESTMENT' ? 'investment' : tx.type === 'CREDIT' ? 'credit' : 'expense'}">
          ${state.categories.find((c) => c.name === tx.category)?.emoji || '📦'}
        </span>
        <div class="detail-amount">${txAmount(tx, { masked })}</div>
        <div class="detail-merchant">${tx.merchant}</div>
        <div class="detail-meta">${formatDateTime(tx.dateTime)} · ${tx.currency}</div>
        <div class="row" style="justify-content:center;gap:6px;margin-top:12px">
          <span class="badge">${TX_TYPES[tx.type]?.label || tx.type}</span>
          <span class="badge">${tx.category}</span>
          ${tx.reimbursable ? html`<span class="badge">${tx.reimbursed ? 'Reimbursed' : 'Reimbursable'}</span>` : ''}
        </div>
      </div>

      <div class="card">
        <div class="detail-rows">
          ${row('Account', account ? `${account.bankName} ••${account.last4}` : '')}
          ${row('Note', tx.note)}
          ${row('Tags', tx.tags?.length ? tx.tags.map((tag) => html`<span class="chip small">#${tag}</span>`) : '')}
          ${row('Goal', goal ? goal.name : '')}
          ${row('Bill', bill ? bill.name : '')}
          ${row('Added', formatDateTime(tx.createdAt))}
        </div>
      </div>

      ${originalSmsCard(tx, { masked })}

      <div class="detail-actions">
        <button class="btn btn-filled" data-action="edit">${raw(icon('edit', { size: 18 }))} Edit</button>
        <button class="btn btn-tonal" data-action="duplicate">${raw(icon('copy', { size: 18 }))} Duplicate</button>
        ${tx.reimbursable
          ? html`<button class="btn btn-outlined" data-action="toggle-reimbursed">
              ${raw(icon('check', { size: 18 }))} ${tx.reimbursed ? 'Mark pending' : 'Mark reimbursed'}
            </button>`
          : ''}
        <button class="btn btn-danger" data-action="delete">${raw(icon('trash', { size: 18 }))} Delete</button>
      </div>
    `;
  },

  actions: {
    'go-back': (el, event, ctx) => ctx.navigate('transactions'),
    edit: (el, event, ctx) => ctx.navigate(`edit/${ctx.params[0]}`),
    duplicate: (el, event, ctx) => {
      const copy = ctx.store.duplicateTransaction(ctx.params[0]);
      if (copy) {
        ctx.toast('Transaction duplicated');
        ctx.navigate(`transaction/${copy.id}`);
      }
    },
    'toggle-reimbursed': (el, event, ctx) => {
      const tx = ctx.store.getState().transactions.find((row) => row.id === ctx.params[0]);
      if (!tx) return;
      ctx.store.setTransactionReimbursed(tx.id, !tx.reimbursed);
      ctx.toast(tx.reimbursed ? 'Marked pending' : 'Marked reimbursed');
    },
    delete: (el, event, ctx) => {
      confirmDialog({
        title: 'Delete transaction?',
        message: 'This cannot be undone.',
        confirmLabel: 'Delete',
        onConfirm: () => {
          ctx.store.deleteTransaction(ctx.params[0]);
          ctx.toast('Transaction deleted');
          ctx.navigate('transactions');
        },
      });
    },
  },
};
