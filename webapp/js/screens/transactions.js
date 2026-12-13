/** Transactions tab: search, type/period filters, per-currency totals, day groups. */

import { formatDayLabel, PERIODS } from '../dates.js';
import { formatMinor, formatTotalsByCurrency, fromMinor } from '../money.js';
import { availableCurrencies, filterTransactions, totalsFor } from '../selectors.js';
import { TX_TYPES, TX_TYPE_KEYS } from '../models.js';
import { buildQuery } from '../router.js';
import {
  chip,
  emptyState,
  html,
  raw,
  txAmount,
  txAvatar,
} from '../ui.js';
import { icon } from '../icons.js';

export const SORTS = [
  { key: 'newest', label: 'Newest first' },
  { key: 'oldest', label: 'Oldest first' },
  { key: 'amount-desc', label: 'Amount: high to low' },
  { key: 'amount-asc', label: 'Amount: low to high' },
  { key: 'merchant', label: 'Merchant A-Z' },
];

export function sortTransactions(rows, sort) {
  const list = [...rows];
  switch (sort) {
    case 'oldest':
      return list.sort((a, b) => a.dateTime.localeCompare(b.dateTime));
    case 'amount-desc':
      // Compared in major units so a 0-decimal currency (JPY) isn't ranked
      // 100x below a 2-decimal one; each row still shows its own currency.
      return list.sort(
        (a, b) => fromMinor(b.amountMinor, b.currency) - fromMinor(a.amountMinor, a.currency),
      );
    case 'amount-asc':
      return list.sort(
        (a, b) => fromMinor(a.amountMinor, a.currency) - fromMinor(b.amountMinor, b.currency),
      );
    case 'merchant':
      return list.sort(
        (a, b) => a.merchant.toLowerCase().localeCompare(b.merchant.toLowerCase()) ||
          b.dateTime.localeCompare(a.dateTime),
      );
    default:
      return list.sort((a, b) => b.dateTime.localeCompare(a.dateTime));
  }
}

/** Groups rows by day, keeping the list's own order (newest or oldest first). */
function groupInOrder(list) {
  const groups = new Map();
  for (const tx of list) {
    const key = tx.dateTime.slice(0, 10);
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(tx);
  }
  return [...groups.entries()].map(([key, txs]) => ({ key, txs }));
}

function filtersFrom(query) {
  return {
    query: query.get('q') || '',
    type: query.get('type') || 'ALL',
    category: query.get('category') || '',
    currency: query.get('currency') || '',
    accountId: query.get('account') || '',
    period: query.get('period') || 'ALL',
    sort: SORTS.some((row) => row.key === query.get('sort')) ? query.get('sort') : 'newest',
  };
}

function hasFilters(filters) {
  return Boolean(filters.query || filters.category || filters.currency || filters.accountId) ||
    filters.type !== 'ALL' || filters.period !== 'ALL';
}

export default {
  id: 'transactions',
  title: 'Transactions',
  tab: 'transactions',
  header: 'tab',

  render(ctx) {
    const state = ctx.store.getState();
    const masked = state.settings.hideAmounts;
    const filters = filtersFrom(ctx.query);
    const rows = filterTransactions(state, filters);
    const totals = totalsFor(rows);
    const sorted = sortTransactions(rows, filters.sort);
    // Day headers only make sense while the list is ordered by date.
    const byDay = filters.sort === 'newest' || filters.sort === 'oldest';
    const groups = byDay ? groupInOrder(sorted) : [];
    const currencies = availableCurrencies(state);
    const categories = state.categories.map((c) => c.name);
    const accounts = state.accounts;

    const txRow = (tx) => html`<button class="tx-row" data-action="open-tx" data-id="${tx.id}">
      ${txAvatar(state, tx)}
      <span class="tx-main">
        <span class="tx-merchant">${tx.merchant}</span>
        <span class="tx-meta">${tx.category}${tx.tags?.length ? ` · #${tx.tags.join(' #')}` : ''}</span>
      </span>
      <span class="tx-amount">${txAmount(tx, { masked })}<small>${tx.currency}</small></span>
    </button>`;

    const totalsLine = (map, fallback) => {
      const lines = formatTotalsByCurrency(map, { masked });
      return lines.length ? lines.join(' · ') : fallback;
    };

    return html`
      <form data-form="search" class="search-field" style="margin-bottom:12px">
        ${raw(icon('search', { size: 20 }))}
        <input class="input" type="search" name="q" value="${filters.query}" placeholder="Search merchant, category, note, tag" autocomplete="off" />
      </form>

      <div class="chip-row" style="padding-bottom:4px">
        ${chip({ label: 'All', selected: filters.type === 'ALL', action: 'set-type', value: 'ALL' })}
        ${TX_TYPE_KEYS.map((type) => chip({ label: TX_TYPES[type].plural, selected: filters.type === type, action: 'set-type', value: type }))}
      </div>

      <div class="chip-row">
        ${PERIODS.map((period) => chip({ label: period.label, selected: filters.period === period.key, action: 'set-period', value: period.key, className: 'small' }))}
        ${chip({
          label: filters.category || filters.currency || filters.accountId ? 'Filters on' : 'Filters',
          selected: Boolean(filters.category || filters.currency || filters.accountId),
          action: 'open-filters',
          className: 'small',
        })}
        ${hasFilters(filters) ? chip({ label: 'Clear', action: 'clear-filters', className: 'small' }) : ''}
      </div>

      <div class="chip-row" style="padding-top:0;gap:8px">
        <select class="filter-select" data-change-action="set-sort" aria-label="Sort transactions">
          ${SORTS.map(
            (sort) => html`<option value="${sort.key}" ${sort.key === filters.sort ? raw('selected') : ''}>${sort.label}</option>`,
          )}
        </select>
        ${accounts.length
          ? html`<select class="filter-select" data-change-action="set-account" aria-label="Filter by account">
              <option value="">All accounts</option>
              ${accounts.map(
                (account) =>
                  html`<option value="${account.id}" ${account.id === filters.accountId ? raw('selected') : ''}>
                    ${account.bankName} ••${account.last4} · ${account.currency}
                  </option>`,
              )}
            </select>`
          : ''}
      </div>

      <div class="section" style="margin-top:12px">
        <div class="tx-totals">
          <div>
            <div class="tx-total-label">Income</div>
            <div class="tx-total-value amount-income">${totalsLine(totals.income, formatMinor(0, state.settings.currency, { masked }))}</div>
          </div>
          <div>
            <div class="tx-total-label">Spent</div>
            <div class="tx-total-value amount-expense">${totalsLine(totals.expense, formatMinor(0, state.settings.currency, { masked }))}</div>
          </div>
          <div>
            <div class="tx-total-label">Net</div>
            <div class="tx-total-value">${totalsLine(totals.net, formatMinor(0, state.settings.currency, { masked }))}</div>
          </div>
        </div>
      </div>

      <div class="section" style="margin-top:4px">
        ${rows.length
          ? byDay
            ? groups.map(
                (group) => html`
                  <div class="tx-day-header">
                    <span>${formatDayLabel(group.txs[0].dateTime)}</span>
                    <span>${formatTotalsByCurrency(totalsFor(group.txs).expense, { masked }).join(' · ')}</span>
                  </div>
                  <div class="card tight" style="padding-top:2px;padding-bottom:2px">
                    ${group.txs.map(txRow)}
                  </div>
                `,
              )
            : html`<div class="card tight" style="padding-top:2px;padding-bottom:2px">${sorted.map(txRow)}</div>`
          : emptyState({
              glyph: hasFilters(filters) ? 'search' : 'receipt',
              title: hasFilters(filters) ? 'Nothing matches those filters' : 'No transactions yet',
              body: hasFilters(filters)
                ? 'Try another search, type or period.'
                : 'Your transactions from every account will show up here.',
              actions: hasFilters(filters)
                ? html`<button class="btn btn-tonal btn-sm" data-action="clear-filters">Clear filters</button>`
                : html`<button class="btn btn-filled btn-sm" data-action="go-add">Add transaction</button>`,
            })}
      </div>
    `;
  },

  actions: {
    'set-type': (el, event, ctx) => {
      const next = new URLSearchParams(ctx.query);
      if (el.dataset.value === 'ALL') next.delete('type');
      else next.set('type', el.dataset.value);
      ctx.navigate(`transactions${buildQuery(Object.fromEntries(next))}`);
    },
    'set-period': (el, event, ctx) => {
      const next = new URLSearchParams(ctx.query);
      if (el.dataset.value === 'ALL') next.delete('period');
      else next.set('period', el.dataset.value);
      ctx.navigate(`transactions${buildQuery(Object.fromEntries(next))}`);
    },
    'clear-filters': (el, event, ctx) => ctx.navigate('transactions'),
    'open-tx': (el, event, ctx) => ctx.navigate(`transaction/${el.dataset.id}`),
    'go-add': (el, event, ctx) => ctx.navigate('add'),
    'open-filters': (el, event, ctx) => {
      const state = ctx.store.getState();
      const filters = filtersFrom(ctx.query);
      const categories = state.categories.map((c) => ({ value: c.name, label: `${c.emoji} ${c.name}` }));
      const currencies = availableCurrencies(state).map((code) => ({ value: code, label: code }));
      const accounts = state.accounts.map((a) => ({ value: a.id, label: `${a.bankName} ••${a.last4}` }));
      ctx.openSheet({
        title: 'Filters',
        formId: 'filters',
        body: html`
          <div class="field">
            <label>Category</label>
            <select class="select" name="category">
              <option value="">Any category</option>
              ${categories.map((option) => html`<option value="${option.value}" ${option.value === filters.category ? raw('selected') : ''}>${option.label}</option>`)}
            </select>
          </div>
          <div class="field">
            <label>Currency</label>
            <select class="select" name="currency">
              <option value="">Any currency</option>
              ${currencies.map((option) => html`<option value="${option.value}" ${option.value === filters.currency ? raw('selected') : ''}>${option.label}</option>`)}
            </select>
          </div>
          <div class="field">
            <label>Account</label>
            <select class="select" name="account">
              <option value="">Any account</option>
              ${accounts.map((option) => html`<option value="${option.value}" ${option.value === filters.accountId ? raw('selected') : ''}>${option.label}</option>`)}
            </select>
          </div>
        `,
        actions: [
          { label: 'Reset', action: 'reset', variant: 'text' },
          { label: 'Apply', action: 'apply', variant: 'filled', submit: true },
        ],
        onSubmit: (form) => {
          const data = new FormData(form);
          const next = Object.fromEntries(ctx.query);
          for (const key of ['category', 'currency', 'account']) {
            const value = String(data.get(key) || '');
            if (value) next[key] = value;
            else delete next[key];
          }
          ctx.closeOverlay();
          ctx.navigate(`transactions${buildQuery(next)}`);
        },
        onAction: (action) => {
          if (action === 'reset') {
            ctx.closeOverlay();
            ctx.navigate('transactions');
          }
        },
      });
    },
  },

  changes: {
    'set-sort': (el, event, ctx) => {
      const next = Object.fromEntries(ctx.query);
      if (el.value && el.value !== 'newest') next.sort = el.value;
      else delete next.sort;
      ctx.navigate(`transactions${buildQuery(next)}`);
    },
    'set-account': (el, event, ctx) => {
      const next = Object.fromEntries(ctx.query);
      if (el.value) next.account = el.value;
      else delete next.account;
      ctx.navigate(`transactions${buildQuery(next)}`);
    },
  },

  forms: {
    search: (form, ctx) => {
      const data = new FormData(form);
      const next = Object.fromEntries(ctx.query);
      const q = String(data.get('q') || '').trim();
      if (q) next.q = q;
      else delete next.q;
      ctx.navigate(`transactions${buildQuery(next)}`);
    },
  },
};
