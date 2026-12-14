/** Settings hub and its subpages: categories, accounts, data & privacy. */

import { currencyCodes, formatMinor, minorToInput, parseAmount, toMinor } from '../money.js';
import { TX_TYPE_KEYS, parseTags } from '../models.js';
import {
  ACTION_FIELDS,
  ACTION_FIELD_KEYS,
  ACTION_TYPE_LABELS,
  OP_LABELS,
  RULE_FIELDS,
  RULE_FIELD_KEYS,
  accountKey,
  describeConditions,
  describeRule,
  isSupportedAction,
} from '../rules.js';
import { accountBalance, unknownCurrencies } from '../selectors.js';
import { promptOpeningBalances } from '../opening-balance.js';
import { confirmDialog, emptyState, html, raw, sectionHeader } from '../ui.js';
import { icon } from '../icons.js';

export const APP_VERSION = '0.1.0';

function download(filename, text, mime = 'application/json') {
  const blob = new Blob([text], { type: mime });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function csvEscape(value) {
  const text = value == null ? '' : String(value);
  return /[",\n\r]/.test(text) ? `"${text.replaceAll('"', '""')}"` : text;
}

export function transactionsToCsv(state) {
  const header = ['date', 'merchant', 'category', 'type', 'amount', 'currency', 'account', 'note', 'tags'];
  const lines = [header.join(',')];
  for (const tx of [...state.transactions].sort((a, b) => a.dateTime.localeCompare(b.dateTime))) {
    const account = state.accounts.find((a) => a.id === tx.accountId);
    lines.push(
      [
        tx.dateTime,
        tx.merchant,
        tx.category,
        tx.type,
        minorToInput(tx.amountMinor, tx.currency),
        tx.currency,
        account ? `${account.bankName} ••${account.last4}` : '',
        tx.note,
        (tx.tags || []).join(' '),
      ]
        .map(csvEscape)
        .join(','),
    );
  }
  return lines.join('\r\n');
}

function row({ iconName, label, sub = '', action = '', trailing = '', attrs = '' }) {
  return html`<button class="settings-row" data-action="${action}" ${raw(attrs)}>
    <span class="settings-icon">${raw(icon(iconName, { size: 20 }))}</span>
    <span class="settings-label">
      <span class="primary">${label}</span>
      ${sub ? html`<span class="secondary">${sub}</span>` : ''}
    </span>
    ${trailing || raw(icon('chevron-right', { size: 18, className: 'chevron' }))}
  </button>`;
}

function toggleRow({ iconName, label, sub = '', action = '', on = false }) {
  return html`<button class="settings-row" data-action="${action}" aria-pressed="${on}">
    <span class="settings-icon">${raw(icon(iconName, { size: 20 }))}</span>
    <span class="settings-label">
      <span class="primary">${label}</span>
      ${sub ? html`<span class="secondary">${sub}</span>` : ''}
    </span>
    <span class="switch ${on ? 'on' : ''}" aria-hidden="true"></span>
  </button>`;
}

// ---------------------------------------------------------------- subpages

function categoriesPage(ctx) {
  const state = ctx.store.getState();
  return html`
    ${sectionHeader(
      `${state.categories.length} categories`,
      raw(`<button class="section-action" data-action="add-category">${icon('plus', { size: 14 })} Add</button>`),
    )}
    <div class="settings-group">
      ${state.categories.map(
        (cat) => html`<div class="settings-row" style="cursor:default">
          <span class="settings-icon" style="background:color-mix(in srgb, ${cat.color} 18%, var(--surface-container-high))">${cat.emoji}</span>
          <span class="settings-label">
            <span class="primary">${cat.name}</span>
            <span class="secondary">${cat.isIncome ? 'Income' : 'Expense'}${cat.builtIn ? ' · built-in' : ''}</span>
          </span>
          <button class="icon-btn" data-action="edit-category" data-name="${cat.name}" aria-label="Edit ${cat.name}">${raw(icon('edit', { size: 20 }))}</button>
          ${cat.builtIn
            ? ''
            : html`<button class="icon-btn" data-action="delete-category" data-name="${cat.name}" aria-label="Delete ${cat.name}">${raw(icon('trash', { size: 20 }))}</button>`}
        </div>`,
      )}
    </div>
    <p class="t-body-sm" style="margin-top:12px;padding:0 4px">
      Built-in categories can be renamed but not deleted. Deleting a category moves its transactions to Others.
    </p>
  `;
}

function accountsPage(ctx) {
  const state = ctx.store.getState();
  const masked = state.settings.hideAmounts;
  return html`
    ${sectionHeader(
      'Accounts',
      raw(`<button class="section-action" data-action="add-account">${icon('plus', { size: 14 })} Add</button>`),
    )}
    ${state.accounts.length
      ? html`<div class="settings-group">
          ${state.accounts.map((account) => {
            const shown = accountBalance(state, account);
            return html`<div class="settings-row" style="cursor:default">
              <span class="settings-icon" style="background:color-mix(in srgb, ${account.color} 20%, var(--surface-container-high))">${raw(icon('bank', { size: 20 }))}</span>
              <span class="settings-label">
                <span class="primary">${account.bankName} ••${account.last4}</span>
                <span class="secondary">
                  ${account.currency}${shown.minor != null ? ` · ${formatMinor(shown.minor, account.currency, { masked })}` : ''}
                  ${account.openingBalanceMinor != null
                    ? ` · opening ${formatMinor(account.openingBalanceMinor, account.currency, { masked })} since ${account.openingAsOf || 'start'}`
                    : ' · no opening balance'}
                </span>
              </span>
              <button class="icon-btn" data-action="edit-account" data-id="${account.id}" aria-label="Edit account">${raw(icon('edit', { size: 20 }))}</button>
              <button class="icon-btn" data-action="delete-account" data-id="${account.id}" aria-label="Delete account">${raw(icon('trash', { size: 20 }))}</button>
            </div>`;
          })}
        </div>`
      : html`<div class="empty-state">
          <div class="empty-glyph">${raw(icon('bank', { size: 30 }))}</div>
          <h3>No accounts yet</h3>
          <p>Add a bank account to tie transactions to it and see balances.</p>
          <button class="btn btn-filled btn-sm" data-action="add-account">Add an account</button>
        </div>`}
  `;
}

function rulesPage(ctx) {
  const state = ctx.store.getState();
  return html`
    ${sectionHeader(
      `${state.rules.length} rule${state.rules.length === 1 ? '' : 's'}`,
      raw(`<button class="section-action" data-action="add-rule">${icon('plus', { size: 14 })} New rule</button>`),
    )}
    ${state.rules.length
      ? html`<div class="settings-group">
          ${state.rules.map(
            (rule) => html`<div class="settings-row" style="cursor:default">
              <button
                class="switch ${rule.enabled ? 'on' : ''}"
                data-action="toggle-rule"
                data-id="${rule.id}"
                aria-pressed="${rule.enabled}"
                aria-label="${rule.enabled ? 'Disable' : 'Enable'} ${rule.name}"
              ></button>
              <span class="settings-label" style="cursor:pointer" data-action="edit-rule" data-id="${rule.id}">
                <span class="primary">${rule.name}</span>
                <span class="secondary">${describeConditions(rule)}</span>
                <span class="secondary">${describeRule(rule)}</span>
              </span>
              <button class="icon-btn" data-action="edit-rule" data-id="${rule.id}" aria-label="Edit rule">${raw(icon('edit', { size: 20 }))}</button>
              <button class="icon-btn" data-action="delete-rule" data-id="${rule.id}" aria-label="Delete rule">${raw(icon('trash', { size: 20 }))}</button>
            </div>`,
          )}
        </div>`
      : emptyState({
          glyph: 'filter',
          title: 'No rules yet',
          body: 'A rule changes transactions as they come in: set their category, tag them, or block them.',
          actions: html`<button class="btn btn-filled btn-sm" data-action="add-rule">Create a rule</button>`,
        })}

    <div class="row wrap" style="gap:8px;margin-top:16px">
      <button class="btn btn-tonal btn-sm" data-action="apply-rules-all">Apply to all transactions</button>
      <button class="btn btn-outlined btn-sm" data-action="apply-rules-uncategorized">Apply to uncategorized</button>
    </div>
    <p class="t-body-sm" style="margin-top:12px;padding:0 4px">
      Rules also run automatically when you import CSV or SMS.
    </p>
  `;
}

// The rule being edited, kept across sheet re-renders (condition add/remove).
let ruleDraft = null;

function valueControl(condition, index, state) {
  if (condition.field === 'ACCOUNT') {
    return html`<select class="select" name="c_value_${index}">
      <option value="">Pick an account</option>
      ${state.accounts.map(
        (account) =>
          html`<option value="${accountKey(account)}" ${accountKey(account) === condition.value ? raw('selected') : ''}>
            ${account.bankName} ••${account.last4}
          </option>`,
      )}
    </select>`;
  }
  if (condition.field === 'TYPE') {
    return html`<select class="select" name="c_value_${index}">
      ${TX_TYPE_KEYS.map((type) => html`<option value="${type}" ${type === condition.value ? raw('selected') : ''}>${type}</option>`)}
    </select>`;
  }
  const definition = RULE_FIELDS[condition.field];
  if (definition?.date) {
    return html`<input class="input" type="date" name="c_value_${index}" value="${condition.value}" />`;
  }
  if (definition?.time) {
    return html`<input class="input" type="time" name="c_value_${index}" value="${condition.value}" />`;
  }
  if (definition?.number) {
    return html`<input class="input" inputmode="decimal" name="c_value_${index}" value="${condition.value}" placeholder="Value" />`;
  }
  return html`<input class="input" name="c_value_${index}" value="${condition.value}" placeholder="Value" />`;
}

function renderRuleSheet(ctx, editing) {
  const state = ctx.store.getState();
  const draft = ruleDraft;
  const opsFor = (field) => RULE_FIELDS[field]?.ops ?? ['CONTAINS'];

  ctx.openSheet({
    title: editing ? 'Edit rule' : 'New rule',
    formId: 'rule',
    body: html`
      <div class="field">
        <label>Name</label>
        <input class="input" name="rule_name" value="${draft.name}" placeholder="e.g. Rent goes to Rent" />
      </div>

      <div class="field">
        <label>When</label>

        ${draft.conditions.map(
          (condition, index) => html`<div class="card tight" style="margin-bottom:8px;padding:10px" data-cond-index="${index}">
            <div class="row" style="gap:8px;flex-wrap:wrap">
              ${index > 0
                ? html`<select class="select" name="c_join_${index}" aria-label="Combine with the previous condition" style="min-height:44px;max-width:84px">
                    <option value="AND" ${condition.join !== 'OR' ? raw('selected') : ''}>and</option>
                    <option value="OR" ${condition.join === 'OR' ? raw('selected') : ''}>or</option>
                  </select>`
                : ''}
              <select class="select" name="c_field_${index}" data-overlay-change="change" style="min-height:44px">
                ${RULE_FIELD_KEYS.map(
                  (field) => html`<option value="${field}" ${field === condition.field ? raw('selected') : ''}>${RULE_FIELDS[field].label}</option>`,
                )}
              </select>
              <select class="select" name="c_op_${index}" style="min-height:44px;max-width:150px">
                ${opsFor(condition.field).map(
                  (op) => html`<option value="${op}" ${op === condition.op ? raw('selected') : ''}>${OP_LABELS[op]}</option>`,
                )}
              </select>
              <button type="button" class="icon-btn" data-overlay-action="remove-condition" data-index="${index}" aria-label="Remove condition">
                ${raw(icon('close', { size: 18 }))}
              </button>
            </div>
            <div style="margin-top:8px">${valueControl(condition, index, state)}</div>
          </div>`,
        )}

        <div class="card tight" style="padding:10px;background:var(--surface-container)">
          <div class="t-label-md" style="margin-bottom:6px">Add a condition</div>
          <div class="row" style="gap:8px">
            <select class="select" name="new_field" style="min-height:44px">
              ${RULE_FIELD_KEYS.map((field) => html`<option value="${field}">${RULE_FIELDS[field].label}</option>`)}
            </select>
            <select class="select" name="new_op" style="min-height:44px;max-width:150px">
              ${Object.entries(OP_LABELS).map(([op, label]) => html`<option value="${op}">${label}</option>`)}
            </select>
          </div>
          <div class="row" style="gap:8px;margin-top:8px">
            <input class="input" name="new_value" placeholder="Value" />
            <button type="button" class="btn btn-tonal btn-sm" data-overlay-action="add-condition">Add</button>
          </div>
        </div>
      </div>

      <div class="field">
        <label>Then</label>
        ${draft.actions.map(
          (action, index) => html`<div class="card tight" style="margin-bottom:8px;padding:10px" data-action-index="${index}">
            <div class="row" style="gap:8px;flex-wrap:wrap">
              <select class="select" name="a_field_${index}" data-overlay-change="change" style="min-height:44px">
                ${ACTION_FIELD_KEYS.map(
                  (field) => html`<option value="${field}" ${field === action.field ? raw('selected') : ''}>${ACTION_FIELDS[field].label}</option>`,
                )}
              </select>
              <select class="select" name="a_type_${index}" style="min-height:44px;max-width:150px">
                ${(ACTION_FIELDS[action.field]?.types ?? []).map(
                  (type) => html`<option value="${type}" ${type === action.type ? raw('selected') : ''}>${ACTION_TYPE_LABELS[type]}</option>`,
                )}
              </select>
              <button type="button" class="icon-btn" data-overlay-action="remove-action" data-index="${index}" aria-label="Remove action">
                ${raw(icon('close', { size: 18 }))}
              </button>
            </div>
            ${actionValueControl(action, index, state)}
          </div>`,
        )}

        <div class="card tight" style="padding:10px;background:var(--surface-container)">
          <div class="t-label-md" style="margin-bottom:6px">Add an action</div>
          <div class="row" style="gap:8px;flex-wrap:wrap">
            <select class="select" name="new_a_field" style="min-height:44px">
              ${ACTION_FIELD_KEYS.map((field) => html`<option value="${field}">${ACTION_FIELDS[field].label}</option>`)}
            </select>
            <select class="select" name="new_a_type" style="min-height:44px;max-width:150px">
              ${Object.keys(ACTION_TYPE_LABELS).map(
                (type) => html`<option value="${type}">${ACTION_TYPE_LABELS[type]}</option>`,
              )}
            </select>
          </div>
          <div class="row" style="gap:8px;margin-top:8px">
            <input class="input" name="new_a_value" placeholder="Value" />
            <button type="button" class="btn btn-tonal btn-sm" data-overlay-action="add-action">Add</button>
          </div>
        </div>
      </div>
    `,
    actions: [
      { label: 'Cancel', action: 'cancel', variant: 'text' },
      { label: editing ? 'Save' : 'Create rule', action: 'save', variant: 'filled', submit: true },
    ],
    onAction: (action, el) => {
      if (action === 'cancel') {
        ruleDraft = null;
        ctx.closeOverlay();
        return;
      }
      if (action === 'change') {
        captureRuleForm();
        renderRuleSheet(ctx, editing);
        return;
      }
      if (action === 'remove-condition') {
        captureRuleForm();
        ruleDraft.conditions.splice(Number(el?.dataset?.index), 1);
        renderRuleSheet(ctx, editing);
        return;
      }
      if (action === 'add-condition') {
        captureRuleForm();
        const form = document.querySelector('#overlay-form');
        const field = form?.querySelector('[name="new_field"]')?.value;
        const op = form?.querySelector('[name="new_op"]')?.value;
        const value = form?.querySelector('[name="new_value"]')?.value?.trim();
        if (!field || !op || !value) {
          ctx.toast('Pick a field, an operator and a value');
          return;
        }
        ruleDraft.conditions.push({ field, op, value, join: 'AND' });
        renderRuleSheet(ctx, editing);
        return;
      }
      if (action === 'remove-action') {
        captureRuleForm();
        ruleDraft.actions.splice(Number(el?.dataset?.index), 1);
        renderRuleSheet(ctx, editing);
        return;
      }
      if (action === 'add-action') {
        captureRuleForm();
        const form = document.querySelector('#overlay-form');
        const field = form?.querySelector('[name="new_a_field"]')?.value;
        const type = form?.querySelector('[name="new_a_type"]')?.value;
        const value = form?.querySelector('[name="new_a_value"]')?.value?.trim() ?? '';
        const candidate = { type, field, value };
        if (!field || !type || !isSupportedAction(candidate)) {
          ctx.toast("That action isn't supported");
          return;
        }
        if (type !== 'CLEAR' && type !== 'BLOCK' && !value) {
          ctx.toast('Enter a value for the action');
          return;
        }
        ruleDraft.actions.push(candidate);
        renderRuleSheet(ctx, editing);
      }
    },
    onSubmit: (form) => {
      captureRuleForm();
      const draft = ruleDraft;
      if (!draft.name.trim()) {
        ctx.toast('Give the rule a name');
        return;
      }
      if (!draft.conditions.length) {
        ctx.toast('Add at least one condition');
        return;
      }
      const hasAction = draft.actions.length > 0;
      if (!hasAction) {
        ctx.toast('Pick at least one action');
        return;
      }
      if (editing) ctx.store.updateRule(editing.id, draft);
      else ctx.store.addRule(draft);
      ruleDraft = null;
      ctx.closeOverlay();
      ctx.toast(editing ? 'Rule saved' : 'Rule created');
    },
  });
}

function captureRuleForm() {
  const root = document.querySelector('#overlay-form');
  if (!root || !ruleDraft) return;
  ruleDraft.name = root.querySelector('[name="rule_name"]')?.value ?? ruleDraft.name;
  ruleDraft.conditions = [...root.querySelectorAll('[data-cond-index]')].map((row, index) => ({
    field: row.querySelector('[name^="c_field_"]')?.value ?? '',
    op: row.querySelector('[name^="c_op_"]')?.value ?? '',
    value: row.querySelector('[name^="c_value_"]')?.value ?? '',
    join: index > 0 ? (row.querySelector('[name^="c_join_"]')?.value ?? 'AND') : 'AND',
  }));
  ruleDraft.actions = [...root.querySelectorAll('[data-action-index]')].map((row) => ({
    type: row.querySelector('[name^="a_type_"]')?.value ?? '',
    field: row.querySelector('[name^="a_field_"]')?.value ?? '',
    value: row.querySelector('[name^="a_value_"]')?.value ?? '',
  }));
}

/** The value input for one action: category/type/account pickers, a tag or free text. */
function actionValueControl(action, index, state) {
  if (action.type === 'CLEAR' || action.type === 'BLOCK') return '';
  if (action.field === 'ACCOUNT') {
    return html`<div style="margin-top:8px">
      <select class="select" name="a_value_${index}" aria-label="Account">
        <option value="">Pick an account</option>
        ${state.accounts.map(
          (account) =>
            html`<option value="${accountKey(account)}" ${accountKey(account) === action.value ? raw('selected') : ''}>
              ${account.bankName} ••${account.last4}
            </option>`,
        )}
      </select>
    </div>`;
  }
  if (action.field === 'CATEGORY') {
    return html`<div style="margin-top:8px">
      <select class="select" name="a_value_${index}" aria-label="Category">
        ${state.categories.map(
          (category) =>
            html`<option value="${category.name}" ${category.name === action.value ? raw('selected') : ''}>${category.emoji} ${category.name}</option>`,
        )}
      </select>
    </div>`;
  }
  if (action.field === 'TYPE') {
    return html`<div style="margin-top:8px">
      <select class="select" name="a_value_${index}" aria-label="Type">
        ${TX_TYPE_KEYS.map((type) => html`<option value="${type}" ${type === action.value ? raw('selected') : ''}>${type}</option>`)}
      </select>
    </div>`;
  }
  return html`<div style="margin-top:8px">
    <input class="input" name="a_value_${index}" value="${action.value}" placeholder="${action.field === 'TAGS' ? 'Tag name' : 'Value'}" />
  </div>`;
}

/** Lists the rules a restore couldn't bring over, with the reason for each. */
function showSkippedRules(ctx, skippedRules) {
  ctx.openSheet({
    title: 'Rules not imported',
    body: html`
      <p class="t-body-sm">
        These rules use something the web app can't represent yet. They were left out
        whole - never imported with a changed meaning. You can recreate them in
        Settings → Rules, or tell the developer which shape is missing.
      </p>
      <div class="settings-group" style="margin-top:12px">
        ${skippedRules.map(
          (rule) => html`<div class="settings-row" style="cursor:default">
            <span class="settings-icon">${raw(icon('filter', { size: 20 }))}</span>
            <span class="settings-label">
              <span class="primary">${rule.name}</span>
              <span class="secondary">${rule.reason || 'not supported'}</span>
            </span>
          </div>`,
        )}
      </div>
    `,
    actions: [{ label: 'Close', action: 'close', variant: 'text' }],
    onAction: (action) => {
      if (action === 'close') ctx.closeOverlay();
    },
  });
}

function dataPage(ctx) {
  const state = ctx.store.getState();
  const odd = unknownCurrencies(state);
  return html`
    ${sectionHeader('Backup')}
    <div class="settings-group">
      ${row({ iconName: 'download', label: 'Export backup', sub: 'Everything as one JSON file', action: 'export-backup' })}
      ${row({ iconName: 'upload', label: 'Restore backup', sub: 'Replaces what is in this browser', action: 'import-backup' })}
    </div>

    ${sectionHeader('Transactions')}
    <div class="settings-group">
      ${row({ iconName: 'table', label: 'Import CSV or SMS', sub: 'Bank statement, spreadsheet or SMS export', action: 'go-import' })}
      ${row({ iconName: 'file', label: 'Export CSV', sub: `${state.transactions.length} transactions`, action: 'export-csv' })}
    </div>

    ${odd.size
      ? html`${sectionHeader('Review')}
          <div class="settings-group">
            ${row({
              iconName: 'alert',
              label: 'Unusual currency rows',
              sub: `${[...odd.entries()].map(([code, rows]) => `${code} (${rows.length})`).join(', ')} · not a currency the app knows`,
              action: 'review-currencies',
            })}
          </div>`
      : ''}

    ${sectionHeader('Danger zone')}
    <div class="settings-group">
      ${row({
        iconName: 'broom',
        label: 'Clear all data',
        sub: 'Transactions, budgets, goals and settings',
        action: 'clear-all',
        trailing: raw(icon('chevron-right', { size: 18, className: 'chevron' })),
      })}
    </div>

    <input type="file" id="backup-file" data-file-action="backup" accept=".json,.pennywisebackup,.txt,application/json" hidden />
  `;
}

// -------------------------------------------------------------------- screen

export default {
  id: 'settings',
  title: 'Settings',
  tab: null,
  header: 'push',

  render(ctx) {
    const state = ctx.store.getState();
    const { settings } = state;
    const page = ctx.params[0] || '';
    const theme = settings.theme;

    if (page === 'categories') return categoriesPage(ctx);
    if (page === 'accounts') return accountsPage(ctx);
    if (page === 'data') return dataPage(ctx);
    if (page === 'rules') return rulesPage(ctx);

    const initials = (settings.userName || 'P').trim().charAt(0).toUpperCase();
    return html`
      <div class="card primary-tonal">
        <div class="row" style="gap:16px">
          <span class="avatar lg" style="background:var(--on-primary-container);color:var(--primary-container)">${initials}</span>
          <div class="grow">
            <form data-form="profile" class="row" style="gap:8px">
              <input class="input" name="userName" value="${settings.userName}" placeholder="Your name"
                style="background:transparent;border-color:color-mix(in srgb, var(--on-primary-container) 30%, transparent);color:inherit;min-height:44px" />
              <button class="btn btn-sm" type="submit" style="background:var(--on-primary-container);color:var(--primary-container)">Save</button>
            </form>
            <div class="t-body-sm" style="margin-top:6px;opacity:.75">PennyWise Web · everything stays in this browser</div>
          </div>
        </div>
      </div>

      ${sectionHeader('Appearance')}
      <div class="settings-group">
        <div class="settings-row" style="cursor:default">
          <span class="settings-icon">${raw(icon('palette', { size: 20 }))}</span>
          <span class="settings-label"><span class="primary">Theme</span></span>
          <div class="segmented" style="max-width:240px">
            ${[
              { key: 'system', label: 'Auto', icon: 'monitor' },
              { key: 'light', label: 'Light', icon: 'sun' },
              { key: 'dark', label: 'Dark', icon: 'moon' },
            ].map(
              (option) => html`<button type="button" class="${theme === option.key ? 'selected' : ''}" data-action="set-theme" data-value="${option.key}" title="${option.label}">
                ${raw(icon(option.icon, { size: 16 }))}
              </button>`,
            )}
          </div>
        </div>
        ${toggleRow({ iconName: 'moon', label: 'AMOLED black', sub: 'Pure black in dark theme', action: 'toggle-amoled', on: settings.amoled })}
        ${toggleRow({
          iconName: settings.hideAmounts ? 'eye-off' : 'eye',
          label: 'Hide amounts',
          sub: 'Blur every figure until you show them again',
          action: 'toggle-hide',
          on: settings.hideAmounts,
        })}
      </div>

      ${sectionHeader('Money')}
      <div class="settings-group">
        <div class="settings-row" style="cursor:default">
          <span class="settings-icon">${raw(icon('banknote', { size: 20 }))}</span>
          <span class="settings-label"><span class="primary">Default currency</span></span>
          <select class="select" data-change-action="set-currency" style="max-width:130px;min-height:44px">
            ${currencyCodes().map((code) => html`<option value="${code}" ${code === settings.currency ? raw('selected') : ''}>${code}</option>`)}
          </select>
        </div>
        <div class="settings-row" style="cursor:default">
          <span class="settings-icon">${raw(icon('globe', { size: 20 }))}</span>
          <span class="settings-label"><span class="primary">Number format</span></span>
          <select class="select" data-change-action="set-locale" style="max-width:170px;min-height:44px">
            <option value="en-IN" ${settings.locale === 'en-IN' ? raw('selected') : ''}>English (India)</option>
            <option value="en-US" ${settings.locale === 'en-US' ? raw('selected') : ''}>English (US)</option>
            <option value="en-GB" ${settings.locale === 'en-GB' ? raw('selected') : ''}>English (UK)</option>
          </select>
        </div>
      </div>

      ${sectionHeader('Organise')}
      <div class="settings-group">
        ${row({ iconName: 'tag', label: 'Categories', sub: `${state.categories.length} categories`, action: 'go-categories' })}
        ${row({ iconName: 'bank', label: 'Accounts', sub: `${state.accounts.length} accounts`, action: 'go-accounts' })}
        ${row({ iconName: 'filter', label: 'Rules', sub: `${state.rules.length} rule${state.rules.length === 1 ? '' : 's'} · auto-categorise on import`, action: 'go-rules' })}
      </div>

      ${sectionHeader('Data & privacy')}
      <div class="settings-group">
        ${row({ iconName: 'database', label: 'Backup, import & export', sub: 'Local-first: nothing leaves this device', action: 'go-data' })}
        ${toggleRow({
          iconName: 'lock',
          label: 'No account, no tracking',
          sub: 'This web build never contacts a server',
          action: 'noop',
          on: true,
        })}
      </div>

      ${sectionHeader('About')}
      <div class="settings-group">
        ${row({ iconName: 'info', label: 'PennyWise Web', sub: `Version ${APP_VERSION} · port of the Android app`, action: 'noop', trailing: html`<span class="badge">web</span>` })}
        ${row({ iconName: 'globe', label: 'Desktop layout', sub: 'Same app, wider window', action: 'noop' })}
      </div>

      <p class="t-body-sm" style="text-align:center;margin:24px 0 8px">
        Made local-first. Your data never leaves this browser.
      </p>
    `;
  },

  changes: {
    'set-currency': (el, event, ctx) => ctx.store.updateSettings({ currency: el.value }),
    'set-locale': (el, event, ctx) => ctx.store.updateSettings({ locale: el.value }),
  },

  files: {
    backup: async (file, el, ctx) => {
      const text = await file.text();
      try {
        const { counts, skippedRules = [] } = ctx.store.importBackup(text);
        const parts = [];
        if (counts) {
          if (counts.transactions) parts.push(`${counts.transactions} transactions`);
          if (counts.budgets) parts.push(`${counts.budgets} budgets`);
          if (counts.goals) parts.push(`${counts.goals} goals`);
          if (counts.bills) parts.push(`${counts.bills} bills`);
          if (counts.accounts) parts.push(`${counts.accounts} accounts`);
          if (counts.rules) parts.push(`${counts.rules} rules`);
          if (counts.rulesSkipped) parts.push(`${counts.rulesSkipped} rules not supported`);
        }
        ctx.toast(parts.length ? `Restored ${parts.join(' · ')}` : 'Backup restored', {
          actionLabel: skippedRules.length ? 'Review' : '',
          onAction: skippedRules.length ? () => showSkippedRules(ctx, skippedRules) : null,
          duration: skippedRules.length ? 8000 : 3500,
        });
        // Offer to anchor accounts that came back with rows but no starting figure.
        promptOpeningBalances(ctx, { onDone: () => ctx.navigate('home') });
      } catch (error) {
        ctx.toast(error.message || 'Could not read that backup');
      }
    },
  },

  forms: {
    profile: (form, ctx) => {
      const data = new FormData(form);
      ctx.store.updateSettings({ userName: String(data.get('userName') || '').trim() });
      ctx.toast('Saved');
    },
  },

  actions: {
    noop: () => {},
    'go-categories': (el, event, ctx) => ctx.navigate('settings/categories'),
    'go-accounts': (el, event, ctx) => ctx.navigate('settings/accounts'),
    'go-data': (el, event, ctx) => ctx.navigate('settings/data'),
    'go-rules': (el, event, ctx) => ctx.navigate('settings/rules'),
    'add-rule': (el, event, ctx) => {
      ruleDraft = {
        name: '',
        match: 'AND',
        conditions: [],
        actions: { setCategory: '', addTags: [], removeTags: [], block: false },
      };
      renderRuleSheet(ctx, null);
    },
    'edit-rule': (el, event, ctx) => {
      const rule = ctx.store.getState().rules.find((row) => row.id === el.dataset.id);
      if (!rule) return;
      ruleDraft = structuredClone(rule);
      renderRuleSheet(ctx, rule);
    },
    'toggle-rule': (el, event, ctx) => {
      const rule = ctx.store.getState().rules.find((row) => row.id === el.dataset.id);
      if (!rule) return;
      ctx.store.updateRule(rule.id, { enabled: !rule.enabled });
      ctx.toast(rule.enabled ? 'Rule disabled' : 'Rule enabled');
    },
    'delete-rule': (el, event, ctx) => {
      const rule = ctx.store.getState().rules.find((row) => row.id === el.dataset.id);
      if (!rule) return;
      confirmDialog({
        title: `Delete "${rule.name}"?`,
        message: 'Transactions it already changed stay as they are.',
        onConfirm: () => {
          ctx.store.deleteRule(rule.id);
          ctx.toast('Rule deleted');
        },
      });
    },
    'apply-rules-all': (el, event, ctx) => {
      const { changed } = ctx.store.applyRules();
      ctx.toast(changed ? `${changed} transaction${changed === 1 ? '' : 's'} updated` : 'No transactions matched');
    },
    'apply-rules-uncategorized': (el, event, ctx) => {
      const { changed } = ctx.store.applyRules({ onlyUncategorized: true });
      ctx.toast(changed ? `${changed} transaction${changed === 1 ? '' : 's'} updated` : 'No transactions matched');
    },
    'go-import': (el, event, ctx) => ctx.navigate('import'),
    'set-theme': (el, event, ctx) => ctx.store.updateSettings({ theme: el.dataset.value }),
    'toggle-amoled': (el, event, ctx) => {
      const settings = ctx.store.getState().settings;
      ctx.store.updateSettings({ amoled: !settings.amoled });
    },
    'toggle-hide': (el, event, ctx) => {
      const settings = ctx.store.getState().settings;
      ctx.store.updateSettings({ hideAmounts: !settings.hideAmounts });
    },
    'export-backup': (el, event, ctx) => {
      download(`pennywise-backup-${new Date().toISOString().slice(0, 10)}.json`, ctx.store.exportBackup());
      ctx.toast('Backup downloaded');
    },
    'import-backup': () => document.getElementById('backup-file')?.click(),
    'export-csv': (el, event, ctx) => {
      download(`pennywise-transactions-${new Date().toISOString().slice(0, 10)}.csv`, transactionsToCsv(ctx.store.getState()), 'text/csv');
      ctx.toast('CSV downloaded');
    },
    'review-currencies': (el, event, ctx) => {
      const state = ctx.store.getState();
      const odd = unknownCurrencies(state);
      if (!odd.size) return;
      const masked = state.settings.hideAmounts;
      ctx.openSheet({
        title: 'Unusual currency rows',
        body: html`
          <p class="t-body-sm">
            These rows carry a currency code the app doesn't recognise. It usually means an SMS or
            statement was misread - one phone parser turned "Sm<strong>art</strong> 0806…" into currency
            ART with the phone number as the amount. Check each group: delete it, or change it to the
            right currency (the amount is kept as-is).
          </p>
          ${[...odd.entries()].map(
            ([code, rows]) => html`<div class="card tight" style="margin-top:12px">
              <div class="row between">
                <span class="t-title-md">${code} · ${rows.length} row${rows.length === 1 ? '' : 's'}</span>
                <span class="badge">${formatMinor(
                  rows.reduce((sum, tx) => sum + tx.amountMinor, 0),
                  code,
                  { masked },
                )}</span>
              </div>
              ${rows.slice(0, 5).map(
                (tx) => html`<div class="row between" style="padding:6px 0">
                  <span class="t-body-md" style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap">
                    ${tx.merchant}
                  </span>
                  <span class="t-label-sm">${tx.dateTime.slice(0, 10)} · ${formatMinor(tx.amountMinor, code, { masked })}</span>
                </div>`,
              )}
              ${rows.length > 5 ? html`<div class="t-body-sm">and ${rows.length - 5} more…</div>` : ''}
              <div class="input-row" style="margin-top:10px">
                <select class="select" name="to_${code}" aria-label="Change ${code} to">
                  ${currencyCodes().map(
                    (known) => html`<option value="${known}" ${known === state.settings.currency ? raw('selected') : ''}>${known}</option>`,
                  )}
                </select>
                <button class="btn btn-tonal btn-sm" data-overlay-action="change" data-code="${code}">Change</button>
                <button class="btn btn-danger btn-sm" data-overlay-action="delete" data-code="${code}">Delete</button>
              </div>
            </div>`,
          )}
        `,
        actions: [{ label: 'Close', action: 'close', variant: 'text' }],
        onAction: (action, target) => {
          const code = target?.dataset?.code;
          if (action === 'close') {
            ctx.closeOverlay();
            return;
          }
          if (!code) return;
          if (action === 'delete') {
            const count = ctx.store.deleteTransactions(
              ctx.store.getState().transactions.filter((tx) => tx.currency === code).map((tx) => tx.id),
            );
            ctx.closeOverlay();
            ctx.toast(`Deleted ${count} row${count === 1 ? '' : 's'} in ${code}`);
          } else if (action === 'change') {
            const to = document.querySelector(`#overlay-root [name="to_${code}"]`)?.value;
            const count = ctx.store.changeCurrency(code, to);
            ctx.closeOverlay();
            ctx.toast(`Changed ${count} row${count === 1 ? '' : 's'} from ${code} to ${to}`);
          }
        },
      });
    },
    'clear-all': (el, event, ctx) => {
      confirmDialog({
        title: 'Clear all data?',
        message: 'Every transaction, budget, goal and setting in this browser will be deleted. Export a backup first if you might want it back.',
        confirmLabel: 'Clear everything',
        onConfirm: () => {
          ctx.store.clearAll();
          ctx.toast('All data cleared');
          ctx.navigate('home');
        },
      });
    },
    'add-category': (el, event, ctx) => categorySheet(ctx),
    'edit-category': (el, event, ctx) => {
      const category = ctx.store.getState().categories.find((c) => c.name === el.dataset.name);
      if (category) categorySheet(ctx, category);
    },
    'delete-category': (el, event, ctx) => {
      confirmDialog({
        title: `Delete "${el.dataset.name}"?`,
        message: 'Its transactions move to Others.',
        onConfirm: () => {
          try {
            ctx.store.deleteCategory(el.dataset.name);
            ctx.toast('Category deleted');
          } catch (error) {
            ctx.toast(error.message);
          }
        },
      });
    },
    'add-account': (el, event, ctx) => accountSheet(ctx),
    'edit-account': (el, event, ctx) => {
      const account = ctx.store.getState().accounts.find((a) => a.id === el.dataset.id);
      if (account) accountSheet(ctx, account);
    },
    'delete-account': (el, event, ctx) => {
      confirmDialog({
        title: 'Delete account?',
        message: 'Transactions stay, but lose their account link.',
        onConfirm: () => {
          ctx.store.deleteAccount(el.dataset.id);
          ctx.toast('Account deleted');
        },
      });
    },
  },
};

// ------------------------------------------------------------------- sheets

function categorySheet(ctx, category = null) {
  const editing = Boolean(category);
  ctx.openSheet({
    title: editing ? 'Edit category' : 'New category',
    formId: 'category',
    body: html`
      <div class="field">
        <label>Name</label>
        <input class="input" name="name" value="${category?.name || ''}" placeholder="e.g. Pets" />
      </div>
      <div class="input-row">
        <div class="field">
          <label>Emoji</label>
          <input class="input" name="emoji" value="${category?.emoji || '📦'}" maxlength="4" />
        </div>
        <div class="field">
          <label>Colour</label>
          <input class="input" name="color" type="color" value="${category?.color || '#5C6BC0'}" style="padding:6px" />
        </div>
      </div>
      <label class="row" style="margin-top:16px;gap:12px;cursor:pointer">
        <input type="checkbox" name="isIncome" ${category?.isIncome ? raw('checked') : ''} />
        <span class="t-body-md">This is an income category</span>
      </label>
    `,
    actions: [
      { label: 'Cancel', action: 'cancel', variant: 'text' },
      { label: editing ? 'Save' : 'Add category', action: 'save', variant: 'filled', submit: true },
    ],
    onAction: (action) => {
      if (action === 'cancel') ctx.closeOverlay();
    },
    onSubmit: (form) => {
      const data = new FormData(form);
      const name = String(data.get('name') || '').trim();
      const emoji = String(data.get('emoji') || '📦');
      const color = String(data.get('color') || '#5C6BC0');
      const isIncome = data.get('isIncome') === 'on';
      try {
        if (editing) {
          if (name !== category.name) ctx.store.renameCategory(category.name, name);
          ctx.store.updateCategory(name, { emoji, color, isIncome });
        } else {
          ctx.store.addCategory({ name, emoji, color, isIncome });
        }
        ctx.closeOverlay();
        ctx.toast(editing ? 'Category updated' : 'Category added');
      } catch (error) {
        ctx.toast(error.message);
      }
    },
  });
}

function accountSheet(ctx, account = null) {
  const editing = Boolean(account);
  const currency = account?.currency || ctx.store.getState().settings.currency;
  ctx.openSheet({
    title: editing ? 'Edit account' : 'New account',
    formId: 'account',
    body: html`
      <div class="field">
        <label>Bank / account name</label>
        <input class="input" name="bankName" value="${account?.bankName || ''}" placeholder="e.g. HDFC Bank" />
      </div>
      <div class="input-row">
        <div class="field">
          <label>Last 4 digits</label>
          <input class="input" name="last4" inputmode="numeric" maxlength="4" value="${account?.last4 || ''}" placeholder="1234" />
        </div>
        <div class="field">
          <label>Currency</label>
          <select class="select" name="currency">
            ${currencyCodes().map((code) => html`<option value="${code}" ${code === currency ? raw('selected') : ''}>${code}</option>`)}
          </select>
        </div>
      </div>
      <div class="field">
        <label>Current balance (optional)</label>
        <input class="input" name="balance" inputmode="decimal" value="${account?.balanceMinor != null ? minorToInput(account.balanceMinor, account.currency) : ''}" placeholder="0.00" />
      </div>
      <div class="field">
        <label>Opening balance (optional)</label>
        <div class="input-row">
          <input
            class="input"
            name="opening"
            inputmode="decimal"
            value="${account?.openingBalanceMinor != null ? minorToInput(account.openingBalanceMinor, account.currency) : ''}"
            placeholder="Balance at the start"
          />
          <input class="input" type="date" name="openingAsOf" value="${account?.openingAsOf || ''}" style="max-width:170px" aria-label="Opening as of" />
        </div>
        <span class="t-label-sm">
          When set, the current balance is this plus the account's transactions from that day on.
        </span>
      </div>
      <div class="field">
        <label>Accent colour</label>
        <input class="input" name="color" type="color" value="${account?.color || '#1565C0'}" style="padding:6px" />
      </div>
    `,
    actions: [
      { label: 'Cancel', action: 'cancel', variant: 'text' },
      { label: editing ? 'Save' : 'Add account', action: 'save', variant: 'filled', submit: true },
    ],
    onAction: (action) => {
      if (action === 'cancel') ctx.closeOverlay();
    },
    onSubmit: (form) => {
      const data = new FormData(form);
      const currency = String(data.get('currency') || 'INR');
      const balance = parseAmount(data.get('balance'));
      const opening = parseAmount(data.get('opening'));
      const input = {
        bankName: data.get('bankName'),
        last4: data.get('last4'),
        currency,
        balanceMinor: balance == null ? null : toMinor(balance, currency),
        openingBalanceMinor: opening == null ? null : toMinor(opening, currency),
        openingAsOf: opening == null ? null : String(data.get('openingAsOf') || '') || null,
        color: data.get('color'),
      };
      try {
        if (!String(input.bankName || '').trim()) throw new Error('Enter an account name.');
        if (editing) ctx.store.updateAccount(account.id, input);
        else ctx.store.addAccount(input);
        ctx.closeOverlay();
        ctx.toast(editing ? 'Account updated' : 'Account added');
      } catch (error) {
        ctx.toast(error.message);
      }
    },
  });
}
