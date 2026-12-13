/** Insights tab: period + currency, category donut, monthly bars, merchants, weekdays. */

import { PERIODS, WEEKDAY_SHORT, formatMonthShort, periodRange } from '../dates.js';
import { formatMinor } from '../money.js';
import { SPEND_TYPES, TX_TYPES } from '../models.js';
import {
  availableCurrencies,
  categoryBreakdown,
  dominantCurrency,
  filterTransactions,
  inRange,
  monthlySeries,
  topMerchants,
  weekdaySeries,
} from '../selectors.js';
import { chip, emptyState, html, raw, sectionHeader } from '../ui.js';
import { icon } from '../icons.js';

function donut(code, breakdown, masked) {
  const rows = breakdown.rows.slice(0, 12);
  let cumulative = 0;
  const segments = rows
    .map((row) => {
      const pct = breakdown.totalMinor ? (row.amountMinor / breakdown.totalMinor) * 100 : 0;
      const seg = `<circle cx="21" cy="21" r="15.9155" fill="none" stroke="${row.color}" stroke-width="5.5" pathLength="100" stroke-dasharray="${pct} ${100 - pct}" stroke-dashoffset="${-cumulative}" transform="rotate(-90 21 21)"><title>${row.name}</title></circle>`;
      cumulative += pct;
      return seg;
    })
    .join('');
  return `<div class="donut-wrap">
    <svg viewBox="0 0 42 42" width="180" height="180" role="img" aria-label="Spending by category">
      <circle cx="21" cy="21" r="15.9155" fill="none" stroke="var(--surface-container-highest)" stroke-width="5.5"/>
      ${segments}
    </svg>
    <div class="donut-center">
      <span class="donut-label">Spent</span>
      <span class="donut-total">${formatMinor(breakdown.totalMinor, code, { masked })}</span>
    </div>
  </div>`;
}

function bars(series, code, masked) {
  const max = Math.max(...series.map((row) => row.spentMinor), 1);
  return series
    .map(
      (row, index) => `<div class="bar-col">
        <div class="bar-track">
          <div class="bar ${index === series.length - 1 ? 'current' : ''}" style="height:${Math.max(2, (row.spentMinor / max) * 100)}%" title="${formatMinor(row.spentMinor, code, { masked })}"></div>
        </div>
        <span class="bar-label">${row.label}</span>
      </div>`,
    )
    .join('');
}

function weekdayBars(values, code, masked) {
  const max = Math.max(...values, 1);
  return values
    .map(
      (minor, index) => `<div class="wd">
        <div class="wd-bar" style="height:${Math.max(2, (minor / max) * 100)}%" title="${formatMinor(minor, code, { masked })}"></div>
        <span class="wd-label">${WEEKDAY_SHORT[index].slice(0, 2)}</span>
      </div>`,
    )
    .join('');
}

export default {
  id: 'analytics',
  title: 'Insights',
  tab: 'analytics',
  header: 'tab',

  render(ctx) {
    const state = ctx.store.getState();
    const masked = state.settings.hideAmounts;
    const period = PERIODS.some((row) => row.key === ctx.query.get('period')) ? ctx.query.get('period') : 'THIS_MONTH';
    const currencies = availableCurrencies(state);
    const currency = currencies.includes(ctx.query.get('currency')) ? ctx.query.get('currency') : dominantCurrency(state);
    const filters = { currency, period };
    const rows = filterTransactions(state, filters);
    const [start, end] = periodRange(period) ?? [null, null];
    const spentIn = (from, to) =>
      state.transactions
        .filter((tx) => tx.currency === currency && SPEND_TYPES.has(tx.type) && inRange(tx, from, to))
        .reduce((sum, tx) => sum + tx.amountMinor, 0);
    const spentMinor = spentIn(start, end);
    let previous = null;
    if (start && end) {
      const length = end.getTime() - start.getTime();
      previous = spentIn(new Date(start.getTime() - length - 1), new Date(start.getTime() - 1));
    }
    const deltaPct = previous ? Math.round(((spentMinor - previous) / previous) * 100) : null;
    const breakdown = categoryBreakdown(state, rows, currency);
    const series = monthlySeries(state, 6, currency);
    const merchants = topMerchants(rows, currency, 5);
    const weekdays = weekdaySeries(rows, currency);
    const spendCount = rows.filter((tx) => SPEND_TYPES.has(tx.type)).length;
    const periodLabel = PERIODS.find((row) => row.key === period)?.label ?? 'This month';
    const drillPeriod = period === 'ALL' ? 'ALL' : period;

    return html`
      <div class="period-tabs">
        ${PERIODS.map((row) =>
          chip({ label: row.label, selected: row.key === period, action: 'set-period', value: row.key, className: 'small' }),
        )}
      </div>

      ${currencies.length > 1
        ? html`<div class="chip-row">
            ${currencies.map((code) =>
              chip({ label: code, selected: code === currency, action: 'set-currency', value: code, className: 'small' }),
            )}
          </div>`
        : ''}

      <div class="section" style="margin-top:8px">
        <div class="analytics-headline">
          <div>
            <div class="t-body-md muted">${periodLabel} · spending</div>
            <div class="total">${formatMinor(spentMinor, currency, { masked })}</div>
            <div class="t-body-sm">
              ${spendCount} transaction${spendCount === 1 ? '' : 's'}
              ${deltaPct != null
                ? ` · ${deltaPct >= 0 ? '+' : ''}${deltaPct}% vs previous period`
                : ''}
            </div>
          </div>
          <span class="badge">${raw(icon(deltaPct != null && deltaPct > 0 ? 'trending-up' : 'trending-down', { size: 14 }))} ${currency}</span>
        </div>
      </div>

      ${spentMinor > 0
        ? html`
            <div class="section">
              ${sectionHeader('By category')}
              <div class="card">
                <div class="donut-layout">
                  ${raw(donut(currency, breakdown, masked))}
                  <div class="legend">
                    ${breakdown.rows.map(
                      (row) => html`<button class="legend-row" data-action="open-category" data-category="${row.name}">
                        <span class="legend-dot" style="background:${row.color}"></span>
                        <span class="legend-name">${row.emoji} ${row.name}</span>
                        <span class="legend-value">${formatMinor(row.amountMinor, currency, { masked })}</span>
                        <span class="t-label-sm" style="width:38px;text-align:right">${Math.round(row.pct)}%</span>
                      </button>`,
                    )}
                  </div>
                </div>
              </div>
            </div>

            <div class="section">
              ${sectionHeader('Last 6 months')}
              <div class="card">
                <div class="bar-chart">${raw(bars(series, currency, masked))}</div>
                <div class="t-body-sm" style="text-align:center;margin-top:8px">
                  ${series[0]?.label} - ${series[series.length - 1]?.label}, in ${currency}
                </div>
              </div>
            </div>

            ${merchants.length
              ? html`<div class="section">
                  ${sectionHeader('Top merchants')}
                  <div class="card tight">
                    ${merchants.map(
                      (row, index) => html`<div class="row between" style="padding:10px 4px">
                        <span class="row"><span class="badge">${index + 1}</span> ${row.merchant}</span>
                        <span class="col" style="align-items:flex-end">
                          <span class="t-label">${formatMinor(row.amountMinor, currency, { masked })}</span>
                          <span class="t-label-sm">${row.count} txn${row.count === 1 ? '' : 's'}</span>
                        </span>
                      </div>`,
                    )}
                  </div>
                </div>`
              : ''}

            <div class="section">
              ${sectionHeader('By weekday')}
              <div class="card">
                <div class="weekday-chart">${raw(weekdayBars(weekdays, currency, masked))}</div>
              </div>
            </div>
          `
        : emptyState({
            glyph: 'analytics',
            title: 'Nothing to chart yet',
            body:
              rows.length > 0
                ? 'There are transactions in this period, but none counted as spending in ' + currency + '.'
                : 'Add or import transactions and your spending breakdown appears here.',
            actions: html`<button class="btn btn-filled btn-sm" data-action="go-add">Add transaction</button>`,
          })}
    `;
  },

  actions: {
    'set-period': (el, event, ctx) => {
      const next = new URLSearchParams(ctx.query);
      next.set('period', el.dataset.value);
      ctx.navigate(`analytics?${next.toString()}`);
    },
    'set-currency': (el, event, ctx) => {
      const next = new URLSearchParams(ctx.query);
      next.set('currency', el.dataset.value);
      ctx.navigate(`analytics?${next.toString()}`);
    },
    'open-category': (el, event, ctx) => {
      const query = new URLSearchParams(ctx.query);
      const period = query.get('period') || 'THIS_MONTH';
      const currency = query.get('currency') || '';
      ctx.navigate(
        `transactions?category=${encodeURIComponent(el.dataset.category)}&period=${period}${currency ? `&currency=${currency}` : ''}`,
      );
    },
    'go-add': (el, event, ctx) => ctx.navigate('add'),
  },
};
