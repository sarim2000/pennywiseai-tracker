/** Home: greeting, this month's hero figure, figures, budgets, recent rows. */

import { formatDayLabel, formatMonthYear } from '../dates.js';
import { formatMinor, formatTotalsByCurrency } from '../money.js';
import {
  budgetProgress,
  budgetSummary,
  dominantCurrency,
  monthComparison,
  netWorthByCurrency,
  perDay,
  remainingByCurrency,
  topMerchants,
  totalsForMonth,
} from '../selectors.js';
import {
  emptyState,
  html,
  iconButton,
  mascotMarkup,
  progressBar,
  raw,
  sectionHeader,
  txAmount,
  txAvatar,
} from '../ui.js';
import { icon } from '../icons.js';

function greeting(now = new Date()) {
  const hour = now.getHours();
  if (hour < 5) return 'Good night';
  if (hour < 12) return 'Good morning';
  if (hour < 17) return 'Good afternoon';
  return 'Good evening';
}

function glyph(name, size = 18) {
  return raw(icon(name, { size }));
}

export default {
  id: 'home',
  title: 'Home',
  tab: 'home',
  header: 'tab',

  render(ctx) {
    const { store } = ctx;
    const state = store.getState();
    const { settings } = state;
    const masked = settings.hideAmounts;
    const now = new Date();
    const dominant = dominantCurrency(state);
    const month = totalsForMonth(state, now);
    const comparison = monthComparison(state, now);
    const spentMinor = month.expense.get(dominant) ?? 0;
    const incomeMinor = month.income.get(dominant) ?? 0;
    const netMinor = month.net.get(dominant) ?? 0;
    const delta = comparison.rows.find((row) => row.currency === dominant);
    const remaining = remainingByCurrency(state, now);
    const netWorth = netWorthByCurrency(state);
    const recent = state.transactions.slice(0, 6);
    const top = topMerchants(state.transactions.filter((tx) => tx.currency === dominant), dominant, 3);
    const name = settings.userName?.trim();
    const budgetLines = [...state.budgets]
      .map((budget) => ({ budget, progress: budgetProgress(state, budget, now) }))
      .sort((a, b) => b.progress.pct - a.progress.pct)
      .slice(0, 3);
    const otherCurrencies = [...month.expense.entries()].filter(([code, minor]) => code !== dominant && minor > 0);
    const hasBudgetTotals = budgetSummary(state, now).size > 0;

    const trendChip =
      delta?.pct != null
        ? html`<span class="badge" style="${delta.deltaMinor > 0 ? 'color:var(--expense)' : 'color:var(--income)'}">
            ${glyph(delta.deltaMinor > 0 ? 'trending-up' : 'trending-down', 14)}
            ${Math.abs(delta.pct)}% vs last month
          </span>`
        : '';

    return html`
      <div class="greeting-card">
        <div class="greeting-text">
          <h1>${greeting(now)}${name ? `, ${name}` : ''}</h1>
          <p>${formatMonthYear(now)} · here's where your money stands</p>
        </div>
        <div class="owl">${mascotMarkup(48)}</div>
      </div>

      <div class="home-grid" style="margin-top:16px">
        <div>
          <div class="hero-card">
            <div class="hero-eyebrow">
              ${glyph('receipt', 16)}
              <span>Spent this month</span>
              <span class="grow"></span>
              ${iconButton(settings.hideAmounts ? 'eye-off' : 'eye', {
                action: 'toggle-hide',
                label: settings.hideAmounts ? 'Show amounts' : 'Hide amounts',
              })}
            </div>
            <div class="hero-amount">${formatMinor(spentMinor, dominant, { masked })}</div>
            <div class="hero-sub">
              ${otherCurrencies.length
                ? html`Plus ${formatTotalsByCurrency(new Map(otherCurrencies), { masked }).join(' · ')} in other currencies`
                : html`${month.count} transaction${month.count === 1 ? '' : 's'} this month`}
            </div>
            <div class="hero-footer">
              ${trendChip}
              ${hasBudgetTotals ? html`<span class="badge">${glyph('wallet', 14)} Budgets on</span>` : ''}
            </div>
          </div>

          <div class="section">
            <div class="figure-grid">
              <div class="figure">
                <div class="figure-label">${glyph('arrow-down-left', 14)} Spent</div>
                <div class="figure-value amount-expense">${formatMinor(spentMinor, dominant, { masked })}</div>
              </div>
              <div class="figure">
                <div class="figure-label">${glyph('arrow-up-right', 14)} Income</div>
                <div class="figure-value amount-income">${formatMinor(incomeMinor, dominant, { masked })}</div>
              </div>
              <div class="figure">
                <div class="figure-label">${glyph('trending-up', 14)} Net</div>
                <div class="figure-value ${netMinor >= 0 ? 'amount-income' : 'amount-expense'}">
                  ${formatMinor(netMinor, dominant, { masked, signPrefix: netMinor > 0 ? '+' : '' })}
                </div>
              </div>
            </div>
          </div>

          ${remaining.size
            ? html`<div class="section">
                <div class="card primary-tonal">
                  <div class="row between">
                    <span class="t-title-md">Left to spend</span>
                    ${glyph('target', 22)}
                  </div>
                  ${[...remaining.entries()].map(
                    ([code, minor]) => html`<div class="row between" style="margin-top:6px">
                      <span class="t-headline tabular">${formatMinor(minor, code, { masked })}</span>
                      <span class="t-body-sm" style="color:inherit;opacity:.75">
                        ${formatMinor(perDay(minor, now), code, { masked })}/day left
                      </span>
                    </div>`,
                  )}
                </div>
              </div>`
            : ''}

          ${netWorth.size
            ? html`<div class="section">
                <div class="card tight">
                  <div class="row between">
                    <span class="row t-title-md">${glyph('bank', 20)} Accounts</span>
                    <button class="section-action" data-action="go-accounts">Manage</button>
                  </div>
                  ${[...netWorth.entries()].map(
                    ([code, minor]) =>
                      html`<div class="row between" style="padding:8px 0 0">
                        <span class="t-body-md muted">${code}</span>
                        <span class="t-title-md tabular">${formatMinor(minor, code, { masked })}</span>
                      </div>`,
                  )}
                </div>
              </div>`
            : ''}
        </div>

        <div>
          ${budgetLines.length
            ? html`<div class="section" style="margin-top:0">
                ${sectionHeader(
                  'Budgets',
                  raw(`<button class="section-action" data-action="go-plan">See all ${icon('chevron-right', { size: 14 })}</button>`),
                )}
                <div class="card tight">
                  ${budgetLines.map(
                    ({ budget, progress }) => html`
                      <div class="budget-line">
                        <div class="budget-line-head">
                          <span class="name">${budget.name}</span>
                          <span class="figure">${formatMinor(progress.spentMinor, budget.currency, { masked })} / ${formatMinor(progress.limitMinor, budget.currency, { masked })}</span>
                        </div>
                        ${progressBar(progress.pct, { className: progress.over ? 'over' : progress.pct > 80 ? 'warn' : '' })}
                      </div>
                    `,
                  )}
                </div>
              </div>`
            : ''}

          <div class="section" style="${budgetLines.length ? '' : 'margin-top:0'}">
            ${sectionHeader(
              'Recent',
              raw(`<button class="section-action" data-action="go-transactions">See all ${icon('chevron-right', { size: 14 })}</button>`),
            )}
            ${recent.length
              ? html`<div class="card tight">
                  ${recent.map(
                    (tx) => html`<button class="tx-row" data-action="open-tx" data-id="${tx.id}">
                      ${txAvatar(state, tx)}
                      <span class="tx-main">
                        <span class="tx-merchant">${tx.merchant}</span>
                        <span class="tx-meta">${tx.category} · ${formatDayLabel(tx.dateTime)}</span>
                      </span>
                      <span class="tx-amount">${txAmount(tx, { masked })}</span>
                    </button>`,
                  )}
                </div>`
              : emptyState({
                  glyph: 'receipt',
                  title: 'No transactions yet',
                  body: 'Add one by hand, import a CSV, or load a demo ledger to explore.',
                  actions: html`<button class="btn btn-filled btn-sm" data-action="go-add">Add transaction</button>
                    <button class="btn btn-tonal btn-sm" data-action="load-demo">Load demo data</button>
                    <button class="btn btn-outlined btn-sm" data-action="go-import">Import</button>`,
                })}
          </div>

          ${top.length
            ? html`<div class="section">
                ${sectionHeader(
                  'Top merchants',
                  raw(`<button class="section-action" data-action="go-analytics">Insights ${icon('chevron-right', { size: 14 })}</button>`),
                )}
                <div class="card tight">
                  ${top.map(
                    (row, index) => html`<div class="row between" style="padding:10px 4px">
                      <span class="row"><span class="badge">${index + 1}</span> ${row.merchant}</span>
                      <span class="t-label">${formatMinor(row.amountMinor, dominant, { masked })}</span>
                    </div>`,
                  )}
                </div>
              </div>`
            : ''}
        </div>
      </div>
    `;
  },

  actions: {
    'go-add': (el, event, ctx) => ctx.navigate('add'),
    'go-transactions': (el, event, ctx) => ctx.navigate('transactions'),
    'go-plan': (el, event, ctx) => ctx.navigate('plan'),
    'go-analytics': (el, event, ctx) => ctx.navigate('analytics'),
    'go-import': (el, event, ctx) => ctx.navigate('import'),
    'go-accounts': (el, event, ctx) => ctx.navigate('settings/accounts'),
    'open-tx': (el, event, ctx) => ctx.navigate(`transaction/${el.dataset.id}`),
    'toggle-hide': (el, event, ctx) => {
      const state = ctx.store.getState();
      ctx.store.updateSettings({ hideAmounts: !state.settings.hideAmounts });
    },
    'load-demo': (el, event, ctx) => {
      ctx.store.loadDemoData();
      ctx.toast('Demo ledger loaded');
    },
  },
};
