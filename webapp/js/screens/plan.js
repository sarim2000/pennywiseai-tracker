/** Plan tab: Budgets, Bills and Goals behind one switch, as on Android. */

import { currencyCodes, formatMinor, minorToInput, parseAmount, toMinor } from '../money.js';
import {
  budgetProgress,
  budgetSummary,
  dominantCurrency,
} from '../selectors.js';
import { todayISODate } from '../dates.js';
import {
  confirmDialog,
  emptyState,
  html,
  progressBar,
  raw,
  sectionHeader,
} from '../ui.js';
import { icon } from '../icons.js';

const SECTIONS = [
  { key: 'budgets', label: 'Budgets' },
  { key: 'bills', label: 'Bills' },
  { key: 'goals', label: 'Goals' },
];

function currencyOptions(selected) {
  return currencyCodes()
    .map((code) => `<option value="${code}"${code === selected ? ' selected' : ''}>${code}</option>`)
    .join('');
}

function dueLabel(due) {
  const [y, m, d] = String(due).split('-').map(Number);
  const target = new Date(y || 2000, (m || 1) - 1, d || 1);
  const today = new Date();
  today.setHours(0, 0, 0, 0);
  const days = Math.round((target - today) / 86400000);
  if (days < 0) return `Overdue by ${Math.abs(days)} day${Math.abs(days) === 1 ? '' : 's'}`;
  if (days === 0) return 'Due today';
  if (days === 1) return 'Due tomorrow';
  if (days <= 7) return `Due in ${days} days`;
  return `Due ${target.getDate()} ${target.toLocaleString('en', { month: 'short' })}`;
}

// ------------------------------------------------------------------- sheets

function budgetSheet(ctx, budget = null) {
  const state = ctx.store.getState();
  const selected = new Set(budget?.categoryNames ?? []);
  const currency = budget?.currency || state.settings.currency;
  ctx.openSheet({
    title: budget ? 'Edit budget' : 'New budget',
    formId: 'budget',
    body: html`
      <div class="field">
        <label>Name</label>
        <input class="input" name="name" value="${budget?.name || ''}" placeholder="e.g. Food & Dining" />
      </div>
      <div class="field">
        <label>Monthly limit</label>
        <div class="input-row">
          <input class="input" name="limit" inputmode="decimal" value="${budget ? minorToInput(budget.limitMinor, budget.currency) : ''}" placeholder="0" />
          <select class="select" name="currency" style="max-width:110px">${raw(currencyOptions(currency))}</select>
        </div>
      </div>
      <div class="field">
        <label>Categories (leave empty to count everything)</label>
        <div class="category-grid">
          ${state.categories.map(
            (cat) => html`<label class="cat-chip">
              <input type="checkbox" name="categories" value="${cat.name}" ${selected.has(cat.name) ? raw('checked') : ''} hidden />
              <span>${cat.emoji} ${cat.name}</span>
            </label>`,
          )}
        </div>
      </div>
    `,
    actions: [
      { label: 'Cancel', action: 'cancel', variant: 'text' },
      { label: budget ? 'Save' : 'Add budget', action: 'save', variant: 'filled', submit: true },
    ],
    onAction: (action) => {
      if (action === 'cancel') ctx.closeOverlay();
    },
    onSubmit: (form) => {
      const data = new FormData(form);
      const currency = String(data.get('currency') || 'INR');
      const limit = parseAmount(data.get('limit'));
      try {
        if (!limit || limit <= 0) throw new Error('Enter a limit greater than zero.');
        const input = {
          name: data.get('name'),
          categoryNames: data.getAll('categories').map(String),
          limitMinor: toMinor(limit, currency),
          currency,
        };
        if (budget) ctx.store.updateBudget(budget.id, input);
        else ctx.store.addBudget(input);
        ctx.closeOverlay();
        ctx.toast(budget ? 'Budget updated' : 'Budget created');
      } catch (error) {
        ctx.toast(error.message);
      }
    },
  });
}

function goalSheet(ctx, goal = null) {
  const state = ctx.store.getState();
  const currency = goal?.currency || state.settings.currency;
  ctx.openSheet({
    title: goal ? 'Edit goal' : 'New goal',
    formId: 'goal',
    body: html`
      <div class="field">
        <label>Name</label>
        <input class="input" name="name" value="${goal?.name || ''}" placeholder="e.g. Emergency fund" />
      </div>
      <div class="field">
        <label>Emoji</label>
        <input class="input" name="emoji" value="${goal?.emoji || '🎯'}" maxlength="4" style="max-width:120px" />
      </div>
      <div class="field">
        <label>Target</label>
        <div class="input-row">
          <input class="input" name="target" inputmode="decimal" value="${goal ? minorToInput(goal.targetMinor, goal.currency) : ''}" placeholder="0" />
          <select class="select" name="currency" style="max-width:110px">${raw(currencyOptions(currency))}</select>
        </div>
      </div>
      <div class="field">
        <label>Already saved</label>
        <input class="input" name="saved" inputmode="decimal" value="${goal ? minorToInput(goal.savedMinor, goal.currency) : ''}" placeholder="0" />
      </div>
      <div class="field">
        <label>Target date (optional)</label>
        <input class="input" type="date" name="deadline" value="${goal?.deadline || ''}" />
      </div>
    `,
    actions: [
      { label: 'Cancel', action: 'cancel', variant: 'text' },
      { label: goal ? 'Save' : 'Create goal', action: 'save', variant: 'filled', submit: true },
    ],
    onAction: (action) => {
      if (action === 'cancel') ctx.closeOverlay();
    },
    onSubmit: (form) => {
      const data = new FormData(form);
      const currency = String(data.get('currency') || 'INR');
      const target = parseAmount(data.get('target'));
      const saved = parseAmount(data.get('saved')) || 0;
      try {
        if (!target || target <= 0) throw new Error('Enter a target greater than zero.');
        const input = {
          name: data.get('name'),
          emoji: String(data.get('emoji') || '🎯').trim() || '🎯',
          targetMinor: toMinor(target, currency),
          savedMinor: toMinor(saved, currency),
          currency,
          deadline: data.get('deadline') || null,
        };
        if (goal) ctx.store.updateGoal(goal.id, input);
        else ctx.store.addGoal(input);
        ctx.closeOverlay();
        ctx.toast(goal ? 'Goal updated' : 'Goal created');
      } catch (error) {
        ctx.toast(error.message);
      }
    },
  });
}

function contributeSheet(ctx, goal) {
  ctx.openSheet({
    title: `Add to ${goal.name}`,
    formId: 'contribute',
    body: html`
      <div class="field">
        <label>Amount (${goal.currency})</label>
        <input class="input" name="amount" inputmode="decimal" placeholder="0" autofocus />
      </div>
      <div class="row wrap" style="gap:8px;margin-top:8px">
        ${[500, 1000, 5000].map(
          (amount) =>
            html`<button type="button" class="chip" data-overlay-action="quick" data-amount="${amount}">+ ${formatMinor(toMinor(amount, goal.currency), goal.currency)}</button>`,
        ).join('')}
      </div>
    `,
    actions: [
      { label: 'Cancel', action: 'cancel', variant: 'text' },
      { label: 'Add', action: 'save', variant: 'filled', submit: true },
    ],
    onAction: (action, el) => {
      if (action === 'cancel') ctx.closeOverlay();
      if (action === 'quick' && el?.dataset.amount) {
        const input = document.querySelector('#overlay-form [name="amount"]');
        if (input) {
          const current = parseAmount(input.value) || 0;
          input.value = String(current + Number(el.dataset.amount));
          input.focus();
        }
      }
    },
    onSubmit: (form) => {
      const amount = parseAmount(new FormData(form).get('amount'));
      if (!amount || amount <= 0) {
        ctx.toast('Enter an amount greater than zero');
        return;
      }
      ctx.store.contributeToGoal(goal.id, toMinor(amount, goal.currency));
      ctx.closeOverlay();
      ctx.toast('Added to the goal');
    },
  });
}

function billSheet(ctx, bill = null) {
  const state = ctx.store.getState();
  const currency = bill?.currency || state.settings.currency;
  ctx.openSheet({
    title: bill ? 'Edit bill' : 'New bill',
    formId: 'bill',
    body: html`
      <div class="field">
        <label>Name</label>
        <input class="input" name="name" value="${bill?.name || ''}" placeholder="e.g. Netflix" />
      </div>
      <div class="field">
        <label>Amount</label>
        <div class="input-row">
          <input class="input" name="amount" inputmode="decimal" value="${bill ? minorToInput(bill.amountMinor, bill.currency) : ''}" placeholder="0" />
          <select class="select" name="currency" style="max-width:110px">${raw(currencyOptions(currency))}</select>
        </div>
      </div>
      <div class="field">
        <label>Next due</label>
        <input class="input" type="date" name="nextDue" value="${bill?.nextDue || todayISODate()}" />
      </div>
      <div class="field">
        <label>Repeats</label>
        <select class="select" name="cycle">
          ${['MONTHLY', 'YEARLY', 'QUARTERLY', 'WEEKLY'].map(
            (cycle) =>
              html`<option value="${cycle}" ${bill?.cycle === cycle ? raw('selected') : ''}>${cycle.charAt(0) + cycle.slice(1).toLowerCase()}</option>`,
          )}
        </select>
      </div>
      <div class="field">
        <label>Category</label>
        <select class="select" name="category">
          ${state.categories.map(
            (cat) => html`<option value="${cat.name}" ${bill?.category === cat.name ? raw('selected') : ''}>${cat.emoji} ${cat.name}</option>`,
          )}
        </select>
      </div>
    `,
    actions: [
      { label: 'Cancel', action: 'cancel', variant: 'text' },
      { label: bill ? 'Save' : 'Add bill', action: 'save', variant: 'filled', submit: true },
    ],
    onAction: (action) => {
      if (action === 'cancel') ctx.closeOverlay();
    },
    onSubmit: (form) => {
      const data = new FormData(form);
      const currency = String(data.get('currency') || 'INR');
      const amount = parseAmount(data.get('amount'));
      try {
        if (!amount || amount <= 0) throw new Error('Enter an amount greater than zero.');
        const input = {
          name: data.get('name'),
          amountMinor: toMinor(amount, currency),
          currency,
          nextDue: data.get('nextDue'),
          cycle: data.get('cycle'),
          category: data.get('category'),
        };
        if (bill) ctx.store.updateBill(bill.id, input);
        else ctx.store.addBill(input);
        ctx.closeOverlay();
        ctx.toast(bill ? 'Bill updated' : 'Bill added');
      } catch (error) {
        ctx.toast(error.message);
      }
    },
  });
}

// -------------------------------------------------------------------- screen

export default {
  id: 'plan',
  title: 'Plan',
  tab: 'plan',
  header: 'tab',

  render(ctx) {
    const state = ctx.store.getState();
    const masked = state.settings.hideAmounts;
    const section = SECTIONS.some((s) => s.key === ctx.query.get('section')) ? ctx.query.get('section') : 'budgets';
    const now = new Date();

    const tabs = html`<div class="segmented" style="margin-bottom:8px">
      ${SECTIONS.map(
        (tab) => html`<button type="button" class="${tab.key === section ? 'selected' : ''}" data-action="set-section" data-value="${tab.key}">${tab.label}</button>`,
      )}
    </div>`;

    let body = '';
    if (section === 'budgets') {
      const summary = budgetSummary(state, now);
      const totals = [...summary.entries()];
      body = html`
        ${totals.length
          ? html`<div class="plan-hero" style="margin-bottom:16px">
              <div class="t-body-md" style="opacity:.8">Budgeted this month</div>
              ${totals.map(
                ([code, entry]) => html`<div class="row between" style="align-items:baseline">
                  <div class="plan-total">${formatMinor(entry.spentMinor, code, { masked })}</div>
                  <div class="t-body-md" style="opacity:.8">of ${formatMinor(entry.limitMinor, code, { masked })}</div>
                </div>`,
              )}
              ${progressBar(
                totals.reduce((sum, [, entry]) => sum + entry.limitMinor, 0)
                  ? Math.round(
                      (totals.reduce((sum, [, entry]) => sum + entry.spentMinor, 0) /
                        totals.reduce((sum, [, entry]) => sum + entry.limitMinor, 0)) *
                        100,
                    )
                  : 0,
                { className: 'warn' },
              )}
            </div>`
          : ''}
        ${state.budgets.length
          ? state.budgets.map((budget) => {
              const progress = budgetProgress(state, budget, now);
              return html`<div class="card tight" style="margin-bottom:8px">
                <div class="row between">
                  <span class="t-title-md">${budget.name}</span>
                  <span class="row" style="gap:2px">
                    <button class="icon-btn" data-action="edit-budget" data-id="${budget.id}" aria-label="Edit budget">${raw(icon('edit', { size: 20 }))}</button>
                    <button class="icon-btn" data-action="delete-budget" data-id="${budget.id}" aria-label="Delete budget">${raw(icon('trash', { size: 20 }))}</button>
                  </span>
                </div>
                <div class="t-body-sm">${budget.categoryNames.length ? budget.categoryNames.join(' · ') : 'All categories'}</div>
                <div class="row between" style="margin:10px 0 6px">
                  <span class="t-label">${formatMinor(progress.spentMinor, budget.currency, { masked })} spent</span>
                  <span class="t-label ${progress.over ? 'amount-expense' : 'muted'}">
                    ${progress.over
                      ? `${formatMinor(Math.abs(progress.remainingMinor), budget.currency, { masked })} over`
                      : `${formatMinor(progress.remainingMinor, budget.currency, { masked })} left`}
                  </span>
                </div>
                ${progressBar(progress.pct, { className: progress.over ? 'over' : progress.pct > 80 ? 'warn' : '' })}
              </div>`;
            })
          : emptyState({
              glyph: 'target',
              title: 'No budgets yet',
              body: 'Set a monthly limit per category and PennyWise keeps the running total.',
              actions: html`<button class="btn btn-filled btn-sm" data-action="add-budget">Create a budget</button>`,
            })}
        ${state.budgets.length
          ? html`<button class="btn btn-tonal btn-block" data-action="add-budget" style="margin-top:8px">${raw(icon('plus', { size: 18 }))} Add budget</button>`
          : ''}
      `;
    } else if (section === 'bills') {
      const bills = [...state.bills].sort((a, b) => a.nextDue.localeCompare(b.nextDue));
      const monthly = new Map();
      for (const bill of bills) {
        const factor = bill.cycle === 'YEARLY' ? 1 / 12 : bill.cycle === 'QUARTERLY' ? 1 / 3 : bill.cycle === 'WEEKLY' ? 52 / 12 : 1;
        monthly.set(bill.currency, (monthly.get(bill.currency) ?? 0) + bill.amountMinor * factor);
      }
      body = html`
        ${bills.length
          ? html`<div class="card primary-tonal" style="margin-bottom:16px">
              <div class="t-body-md" style="opacity:.8">Recurring bills this month</div>
              ${[...monthly.entries()].map(
                ([code, minor]) => html`<div class="plan-total">${formatMinor(Math.round(minor), code, { masked })}</div>`,
              )}
            </div>`
          : ''}
        ${bills.length
          ? bills.map((bill) => {
              const overdue = dueLabel(bill.nextDue).startsWith('Overdue');
              return html`<div class="card tight" style="margin-bottom:8px">
                <div class="row" style="gap:12px">
                  <span class="avatar square" style="background:var(--surface-container-high)">${bill.emoji}</span>
                  <span class="grow">
                    <span class="row between">
                      <span class="t-title-md">${bill.name}</span>
                      <span class="t-title-md tabular">${formatMinor(bill.amountMinor, bill.currency, { masked })}</span>
                    </span>
                    <span class="row between" style="margin-top:2px">
                      <span class="t-body-sm ${overdue ? 'amount-expense' : ''}">${dueLabel(bill.nextDue)} · ${bill.category}</span>
                      <span class="row" style="gap:2px">
                        <button class="btn btn-tonal btn-sm" data-action="pay-bill" data-id="${bill.id}">Pay</button>
                        <button class="icon-btn" data-action="edit-bill" data-id="${bill.id}" aria-label="Edit bill">${raw(icon('edit', { size: 20 }))}</button>
                        <button class="icon-btn" data-action="delete-bill" data-id="${bill.id}" aria-label="Delete bill">${raw(icon('trash', { size: 20 }))}</button>
                      </span>
                    </span>
                  </span>
                </div>
              </div>`;
            })
          : emptyState({
              glyph: 'repeat',
              title: 'No bills tracked',
              body: 'Add your rent, subscriptions or any repeat payment to see what is coming.',
              actions: html`<button class="btn btn-filled btn-sm" data-action="add-bill">Add a bill</button>`,
            })}
        ${state.bills.length
          ? html`<button class="btn btn-tonal btn-block" data-action="add-bill" style="margin-top:8px">${raw(icon('plus', { size: 18 }))} Add bill</button>`
          : ''}
      `;
    } else {
      body = html`
        ${state.goals.length
          ? html`<div class="goal-grid">
              ${state.goals.map((goal) => {
                const pct = Math.min(100, Math.round((goal.savedMinor / goal.targetMinor) * 100));
                return html`<div class="goal-card">
                  <div class="row between">
                    <span class="row" style="gap:10px"><span style="font-size:24px">${goal.emoji}</span><span class="t-title-md">${goal.name}</span></span>
                    <span class="row" style="gap:2px">
                      <button class="icon-btn" data-action="edit-goal" data-id="${goal.id}" aria-label="Edit goal">${raw(icon('edit', { size: 18 }))}</button>
                      <button class="icon-btn" data-action="delete-goal" data-id="${goal.id}" aria-label="Delete goal">${raw(icon('trash', { size: 18 }))}</button>
                    </span>
                  </div>
                  <div class="row" style="gap:14px">
                    <div class="gauge" style="--pct:${pct};--gauge-color:var(--primary)">
                      <span>${pct}%</span>
                    </div>
                    <div class="grow">
                      <div class="t-title-md tabular">${formatMinor(goal.savedMinor, goal.currency, { masked })}</div>
                      <div class="t-body-sm">of ${formatMinor(goal.targetMinor, goal.currency, { masked })}${goal.deadline ? ` · by ${goal.deadline}` : ''}</div>
                    </div>
                  </div>
                  <button class="btn btn-tonal btn-sm btn-block" data-action="contribute-goal" data-id="${goal.id}">Add money</button>
                </div>`;
              })}
            </div>`
          : emptyState({
              glyph: 'target',
              title: 'No goals yet',
              body: 'Save toward an emergency fund, a trip, or anything else.',
              actions: html`<button class="btn btn-filled btn-sm" data-action="add-goal">Create a goal</button>`,
            })}
        ${state.goals.length
          ? html`<button class="btn btn-tonal btn-block" data-action="add-goal" style="margin-top:12px">${raw(icon('plus', { size: 18 }))} New goal</button>`
          : ''}
      `;
    }

    return html`${tabs}${body}`;
  },

  actions: {
    'set-section': (el, event, ctx) => ctx.navigate(`plan?section=${el.dataset.value}`),
    'add-budget': (el, event, ctx) => budgetSheet(ctx),
    'edit-budget': (el, event, ctx) => {
      const budget = ctx.store.getState().budgets.find((b) => b.id === el.dataset.id);
      if (budget) budgetSheet(ctx, budget);
    },
    'delete-budget': (el, event, ctx) => {
      confirmDialog({
        title: 'Delete budget?',
        message: 'The transactions stay; only the limit goes.',
        onConfirm: () => {
          ctx.store.deleteBudget(el.dataset.id);
          ctx.toast('Budget deleted');
        },
      });
    },
    'add-goal': (el, event, ctx) => goalSheet(ctx),
    'edit-goal': (el, event, ctx) => {
      const goal = ctx.store.getState().goals.find((g) => g.id === el.dataset.id);
      if (goal) goalSheet(ctx, goal);
    },
    'contribute-goal': (el, event, ctx) => {
      const goal = ctx.store.getState().goals.find((g) => g.id === el.dataset.id);
      if (goal) contributeSheet(ctx, goal);
    },
    'delete-goal': (el, event, ctx) => {
      confirmDialog({
        title: 'Delete goal?',
        message: 'Its saved amount will be removed from the goal (transactions are untouched).',
        onConfirm: () => {
          ctx.store.deleteGoal(el.dataset.id);
          ctx.toast('Goal deleted');
        },
      });
    },
    'add-bill': (el, event, ctx) => billSheet(ctx),
    'edit-bill': (el, event, ctx) => {
      const bill = ctx.store.getState().bills.find((b) => b.id === el.dataset.id);
      if (bill) billSheet(ctx, bill);
    },
    'pay-bill': (el, event, ctx) => {
      const tx = ctx.store.payBill(el.dataset.id);
      if (tx) ctx.toast('Bill paid and logged as an expense');
    },
    'delete-bill': (el, event, ctx) => {
      confirmDialog({
        title: 'Delete bill?',
        message: 'Past payments stay in your transactions.',
        onConfirm: () => {
          ctx.store.deleteBill(el.dataset.id);
          ctx.toast('Bill deleted');
        },
      });
    },
  },
};
