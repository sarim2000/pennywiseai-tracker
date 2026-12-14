/**
 * Smart Rules for the web port, following the mobile app's model
 * (docs/rules.md, RuleEngine.kt, SharedRuleEvaluator.kt):
 * - conditions on a transaction's fields, folded left to right with each
 *   condition's own AND/OR;
 * - an ordered list of actions (set/append/prepend/clear a field, tag, block),
 *   applied in order.
 */

import { fromMinor, parseAmount } from './money.js';
import { createRule } from './models.js';

// ---------------------------------------------------------------- conditions

export const RULE_FIELDS = {
  MERCHANT: { label: 'Merchant', ops: ['CONTAINS', 'EQUALS', 'NOT_EQUALS', 'STARTS_WITH'] },
  CATEGORY: { label: 'Category', ops: ['CONTAINS', 'EQUALS', 'NOT_EQUALS', 'STARTS_WITH'] },
  NARRATION: { label: 'Note', ops: ['CONTAINS', 'EQUALS', 'NOT_EQUALS', 'STARTS_WITH'] },
  SMS_TEXT: { label: 'SMS text', ops: ['CONTAINS', 'EQUALS', 'NOT_EQUALS', 'STARTS_WITH'] },
  BANK_NAME: { label: 'Bank name', ops: ['CONTAINS', 'EQUALS', 'NOT_EQUALS', 'STARTS_WITH'] },
  TYPE: { label: 'Type', ops: ['EQUALS', 'NOT_EQUALS', 'IN', 'NOT_IN'], type: true },
  ACCOUNT: { label: 'Account', ops: ['EQUALS', 'NOT_EQUALS'], account: true },
  AMOUNT: { label: 'Amount', ops: ['EQUALS', 'GREATER_THAN', 'LESS_THAN'], number: true },
  TRANSACTION_DATE: { label: 'Date', ops: ['EQUALS', 'LESS_THAN', 'GREATER_THAN'], date: true },
  TRANSACTION_TIME: {
    label: 'Time',
    ops: ['EQUALS', 'LESS_THAN', 'GREATER_THAN', 'LESS_THAN_OR_EQUAL', 'GREATER_THAN_OR_EQUAL'],
    time: true,
  },
  TRANSACTION_HOUR: { label: 'Hour', ops: ['EQUALS', 'LESS_THAN', 'GREATER_THAN'], number: true },
  TRANSACTION_DAY_OF_WEEK: { label: 'Day of week', ops: ['EQUALS', 'IN', 'NOT_EQUALS'], number: true },
  TRANSACTION_DAY_OF_MONTH: { label: 'Day of month', ops: ['EQUALS', 'LESS_THAN', 'GREATER_THAN', 'IN'], number: true },
};

export const RULE_FIELD_KEYS = Object.keys(RULE_FIELDS);

export const OP_LABELS = {
  EQUALS: 'is',
  NOT_EQUALS: 'is not',
  CONTAINS: 'contains',
  STARTS_WITH: 'starts with',
  GREATER_THAN: 'greater than',
  LESS_THAN: 'less than',
  GREATER_THAN_OR_EQUAL: 'at least',
  LESS_THAN_OR_EQUAL: 'at most',
  IN: 'is any of',
  NOT_IN: 'is none of',
};

// ------------------------------------------------------------------- actions

/** What the phone's rule engine can do to a field (supportedActionTypes). */
export const ACTION_FIELDS = {
  CATEGORY: { label: 'Category', types: ['SET', 'CLEAR'], value: 'category' },
  MERCHANT: { label: 'Merchant', types: ['SET', 'APPEND', 'PREPEND', 'CLEAR'], value: 'text' },
  NARRATION: { label: 'Note', types: ['SET', 'APPEND', 'PREPEND', 'CLEAR'], value: 'text' },
  TYPE: { label: 'Type', types: ['SET'], value: 'type' },
  // The phone can name a bank account (or a transfer's from/to leg); the web
  // row has one account, so all of them resolve to it.
  ACCOUNT: { label: 'Account', types: ['SET', 'CLEAR'], value: 'account' },
  TAGS: { label: 'Tags', types: ['ADD_TAG', 'REMOVE_TAG'], value: 'tag' },
  BLOCK: { label: 'Block', types: ['BLOCK'], value: 'none' },
};

/**
 * The account a stored value names: "BankName||1234" (the phone's key), or a
 * bare bank name when it picks exactly one of the user's accounts.
 */
export function resolveAccount(state, value) {
  const raw = String(value ?? '').trim();
  if (!raw) return null;
  const [bank, last4] = raw.includes('||') ? raw.split('||') : [raw, ''];
  const accounts = (state.accounts ?? []).filter(
    (account) =>
      account.bankName.toLowerCase() === bank.trim().toLowerCase() && (!last4 || account.last4 === last4),
  );
  return accounts.length === 1 ? accounts[0] : null;
}

export const ACTION_FIELD_KEYS = Object.keys(ACTION_FIELDS);

export const ACTION_TYPE_LABELS = {
  SET: 'set',
  APPEND: 'append',
  PREPEND: 'prepend',
  CLEAR: 'clear',
  ADD_TAG: 'add tag',
  REMOVE_TAG: 'remove tag',
  BLOCK: 'block',
};

/** Normalises one action; BLOCK is stored on CATEGORY like the phone does. */
export function normalizeRuleAction(action) {
  const type = String(action?.type ?? action?.actionType ?? '').toUpperCase();
  const field = type === 'BLOCK' ? 'CATEGORY' : String(action?.field ?? '').toUpperCase();
  return { type, field, value: String(action?.value ?? '') };
}

/** Whether the web engine can carry this action out. */
export function isSupportedAction(action) {
  const { type, field } = normalizeRuleAction(action);
  if (type === 'BLOCK') return true;
  if (field === 'TAGS') return type === 'ADD_TAG' || type === 'REMOVE_TAG';
  return Boolean(ACTION_FIELDS[field]?.types.includes(type));
}

/** One action in words, for lists. */
export function describeAction(action) {
  const { type, field, value } = normalizeRuleAction(action);
  if (type === 'BLOCK') return 'block';
  const label = ACTION_FIELDS[field]?.label ?? field;
  return `${ACTION_TYPE_LABELS[type] ?? type} ${label.toLowerCase()}${value && type !== 'CLEAR' ? ` "${value}"` : ''}`;
}

/** A rule's actions in one line. */
export function describeRule(rule) {
  const parts = (rule.actions ?? []).map(describeAction);
  return parts.join(' · ') || 'no action';
}

// ----------------------------------------------------------------- matching

/** "BankName||1234", as the phone stores an account condition. */
export function accountKey(account) {
  return account ? `${account.bankName}||${account.last4}` : '';
}

function accountOf(state, tx) {
  return (state.accounts ?? []).find((account) => account.id === tx.accountId) ?? null;
}

/** The calendar parts of a transaction's date-time (one-based ISO weekday). */
export function calendarParts(dateTime) {
  const date = new Date(dateTime);
  if (Number.isNaN(date.getTime())) return null;
  const pad = (n) => String(n).padStart(2, '0');
  return {
    date: `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`,
    minuteOfDay: date.getHours() * 60 + date.getMinutes(),
    hour: date.getHours(),
    dayOfWeek: ((date.getDay() + 6) % 7) + 1,
    dayOfMonth: date.getDate(),
  };
}

function calendarActual(field, parts) {
  switch (field) {
    case 'TRANSACTION_DATE':
      return parts?.date;
    case 'TRANSACTION_TIME':
      return parts?.minuteOfDay;
    case 'TRANSACTION_HOUR':
      return parts?.hour;
    case 'TRANSACTION_DAY_OF_WEEK':
      return parts?.dayOfWeek;
    case 'TRANSACTION_DAY_OF_MONTH':
      return parts?.dayOfMonth;
    default:
      return undefined;
  }
}

function calendarValue(field, raw) {
  const value = String(raw ?? '').trim();
  if (field === 'TRANSACTION_DATE') return /^\d{4}-\d{2}-\d{2}$/.test(value) ? value : null;
  if (field === 'TRANSACTION_TIME') {
    const match = value.match(/^(\d{1,2}):(\d{2})$/);
    return match && Number(match[1]) < 24 && Number(match[2]) < 60
      ? Number(match[1]) * 60 + Number(match[2])
      : null;
  }
  const number = Number(value);
  return value !== '' && Number.isFinite(number) ? number : null;
}

function compare(actual, expected, op) {
  switch (op) {
    case 'IN':
      return expected.includes(actual);
    case 'NOT_IN':
      return !expected.includes(actual);
    case 'EQUALS':
      return actual === expected[0];
    case 'NOT_EQUALS':
      return actual !== expected[0];
    case 'LESS_THAN':
      return actual < expected[0];
    case 'GREATER_THAN':
      return actual > expected[0];
    case 'LESS_THAN_OR_EQUAL':
      return actual <= expected[0];
    case 'GREATER_THAN_OR_EQUAL':
      return actual >= expected[0];
    default:
      return false;
  }
}

function fieldValue(field, tx, state) {
  switch (field) {
    case 'MERCHANT':
      return tx.merchant ?? '';
    case 'CATEGORY':
      return tx.category ?? '';
    case 'NARRATION':
      return tx.note ?? '';
    case 'SMS_TEXT':
      return tx.smsBody ?? '';
    case 'BANK_NAME':
      return accountOf(state, tx)?.bankName ?? '';
    case 'ACCOUNT':
      return accountKey(accountOf(state, tx));
    case 'TYPE':
      return tx.type ?? '';
    case 'AMOUNT':
      return fromMinor(tx.amountMinor ?? 0, tx.currency || 'INR');
    default:
      return '';
  }
}

/** Whether one condition holds for [tx]. */
export function conditionMatches(condition, tx, state) {
  const field = condition.field;
  const op = condition.op;
  const expected = String(condition.value ?? '');

  if (
    RULE_FIELDS[field]?.date ||
    RULE_FIELDS[field]?.time ||
    field === 'TRANSACTION_HOUR' ||
    field === 'TRANSACTION_DAY_OF_WEEK' ||
    field === 'TRANSACTION_DAY_OF_MONTH'
  ) {
    const actual = calendarActual(field, calendarParts(tx.dateTime));
    const parts = op === 'IN' || op === 'NOT_IN' ? expected.split(',') : [expected];
    const values = parts.map((part) => calendarValue(field, part));
    if (actual == null || values.some((value) => value == null)) return false;
    return compare(actual, values, op);
  }

  const actual = fieldValue(field, tx, state);
  const text = (value) => String(value ?? '').toLowerCase();
  switch (op) {
    case 'CONTAINS':
      return text(actual).includes(text(expected));
    case 'EQUALS':
      if (field === 'AMOUNT') {
        const value = parseAmount(expected);
        return value != null && Math.abs(Number(actual) - value) < 0.005;
      }
      return text(actual) === text(expected);
    case 'NOT_EQUALS':
      return text(actual) !== text(expected);
    case 'STARTS_WITH':
      return text(actual).startsWith(text(expected));
    case 'IN':
    case 'NOT_IN': {
      const list = expected.split(',').map((part) => text(part.trim()));
      return op === 'IN' ? list.includes(text(actual)) : !list.includes(text(actual));
    }
    case 'GREATER_THAN':
      return Number(actual) > Number(parseAmount(expected) ?? expected);
    case 'LESS_THAN':
      return Number(actual) < Number(parseAmount(expected) ?? expected);
    default:
      return false;
  }
}

/**
 * Folds the conditions left to right with each one's own join (AND by
 * default), exactly as the mobile evaluator does. A rule with no conditions
 * never fires; `rule.match` is only the default join for older rules.
 */
export function ruleMatches(rule, tx, state) {
  const conditions = rule.conditions ?? [];
  if (!conditions.length) return false;
  let result = null;
  for (const condition of conditions) {
    const matched = conditionMatches(condition, tx, state);
    const join = condition.join || rule.match || 'AND';
    if (result === null) result = matched;
    else result = join === 'OR' ? result || matched : result && matched;
  }
  return Boolean(result);
}

// ----------------------------------------------------------------- applying

/**
 * Runs every enabled rule over [tx], in order.
 * @returns {{ blocked: boolean, ruleIds: string[],
 *   actions: { type: string, field: string, value: string }[] }}
 */
export function runRules(rules, tx, state) {
  const result = { blocked: false, ruleIds: [], actions: [] };
  for (const rule of rules ?? []) {
    if (!rule.enabled) continue;
    if (!ruleMatches(rule, tx, state)) continue;
    result.ruleIds.push(rule.id);
    for (const action of rule.actions ?? []) {
      const normalized = normalizeRuleAction(action);
      if (normalized.type === 'BLOCK') {
        result.blocked = true;
      } else if (normalized.field === 'ACCOUNT') {
        // Resolve the phone's "Bank||1234" to the account it names, if it is
        // one of the user's. A rule naming an account this device doesn't
        // have leaves the row where it is.
        if (normalized.type === 'CLEAR') {
          result.actions.push({ type: 'CLEAR', field: 'ACCOUNT_ID', value: '' });
        } else {
          const account = resolveAccount(state, normalized.value);
          if (account) result.actions.push({ type: 'SET', field: 'ACCOUNT_ID', value: account.id });
        }
      } else {
        result.actions.push(normalized);
      }
    }
  }
  return result;
}

function applyOneAction(next, action) {
  const { type, field, value } = action;
  const append = (current, text, prepend) =>
    prepend ? `${text} ${current ?? ''}`.trim() : `${current ?? ''} ${text}`.trim();
  switch (`${type}:${field}`) {
    case 'SET:CATEGORY':
      next.category = value;
      break;
    case 'CLEAR:CATEGORY':
      next.category = 'Others';
      break;
    case 'SET:TYPE':
      next.type = value;
      break;
    case 'SET:MERCHANT':
      next.merchant = value;
      break;
    case 'APPEND:MERCHANT':
      next.merchant = append(next.merchant, value, false);
      break;
    case 'PREPEND:MERCHANT':
      next.merchant = append(next.merchant, value, true);
      break;
    case 'CLEAR:MERCHANT':
      next.merchant = 'Unknown';
      break;
    case 'SET:NARRATION':
      next.note = value;
      break;
    case 'APPEND:NARRATION':
      next.note = append(next.note, value, false);
      break;
    case 'PREPEND:NARRATION':
      next.note = append(next.note, value, true);
      break;
    case 'CLEAR:NARRATION':
      next.note = '';
      break;
    case 'SET:ACCOUNT_ID':
      next.accountId = value;
      break;
    case 'CLEAR:ACCOUNT_ID':
      next.accountId = null;
      break;
    case 'ADD_TAG:TAGS':
      if (!next.tags.includes(value)) next.tags.push(value);
      break;
    case 'REMOVE_TAG:TAGS':
      next.tags = next.tags.filter((tag) => tag !== value);
      break;
    default:
      break;
  }
}

/** The transaction after a rule run (actions in order), or null when blocked. */
export function applyRuleResult(tx, outcome) {
  if (outcome.blocked) return null;
  const actions = outcome.actions ?? [];
  if (!actions.length) return tx;
  const next = { ...tx, tags: [...(tx.tags ?? [])] };
  for (const action of actions) applyOneAction(next, action);
  return next;
}

// ------------------------------------------------------- phone rule import

function parseJson(value) {
  if (Array.isArray(value)) return value;
  if (value && typeof value === 'object') return value;
  try {
    return JSON.parse(value ?? 'null');
  } catch {
    return null;
  }
}

/**
 * Converts a rule from a phone backup, saying why when it can't:
 * `{ rule }` on success, `{ rule: null, reason }` otherwise.
 *
 * Accepts both stored shapes the phone can read: the compound array
 * (`{field, operator, value, logicalOperator}`) and the legacy single object
 * (`{type: "merchant_contains", value}` for conditions, `{category,
 * transactionType}` for actions).
 */
export function inspectPhoneRule(input) {
  const refuse = (reason) => ({ rule: null, reason });
  const rawConditions = parseJson(input?.conditions);
  const rawActions = parseJson(input?.actions);
  if (!rawConditions) return refuse('conditions are not readable');
  if (!rawActions) return refuse('actions are not readable');

  // Legacy single-condition object.
  let conditionList;
  if (Array.isArray(rawConditions)) {
    conditionList = rawConditions;
  } else if (rawConditions.type === 'merchant_contains' && rawConditions.value) {
    conditionList = [{ field: 'MERCHANT', operator: 'CONTAINS', value: rawConditions.value }];
  } else {
    return refuse('unrecognised conditions');
  }

  const conditions = [];
  for (const [index, condition] of conditionList.entries()) {
    const field = String(condition?.field ?? '').toUpperCase();
    const op = String(condition?.operator ?? '').toUpperCase();
    if (!RULE_FIELDS[field]) return refuse(`unknown condition field "${field}"`);
    if (!RULE_FIELDS[field].ops.includes(op)) return refuse(`unsupported operator "${op}" for ${field}`);
    const join = index === 0 ? 'AND' : String(condition?.logicalOperator ?? 'AND').toUpperCase();
    if (join !== 'AND' && join !== 'OR') return refuse(`unsupported logic "${join}"`);
    conditions.push({ field, op, value: String(condition?.value ?? ''), join });
  }
  if (!conditions.length) return refuse('no conditions');

  // Legacy single-action object.
  let actionList;
  if (Array.isArray(rawActions)) {
    actionList = rawActions;
  } else {
    actionList = [];
    if (rawActions.category) actionList.push({ field: 'CATEGORY', actionType: 'SET', value: rawActions.category });
    if (rawActions.transactionType) actionList.push({ field: 'TYPE', actionType: 'SET', value: rawActions.transactionType });
    if (!actionList.length) return refuse('unrecognised actions');
  }

  const actions = [];
  for (const action of actionList) {
    const type = String(action?.actionType ?? '').toUpperCase();
    const field = String(action?.field ?? '').toUpperCase();
    const value = String(action?.value ?? '').trim();
    if (type === 'BLOCK') {
      actions.push({ type: 'BLOCK', field: 'CATEGORY', value: '' });
      continue;
    }
    if (field === 'TAGS') {
      if ((type !== 'ADD_TAG' && type !== 'REMOVE_TAG') || !value) {
        return refuse(`unsupported tag action "${type}"`);
      }
      actions.push({ type, field: 'TAGS', value });
      continue;
    }
    if (field === 'CATEGORY' && (type === 'SET' || type === 'CLEAR')) {
      actions.push({ type, field: 'CATEGORY', value });
      continue;
    }
    if ((field === 'MERCHANT' || field === 'NARRATION') && ['SET', 'APPEND', 'PREPEND', 'CLEAR'].includes(type)) {
      actions.push({ type, field, value });
      continue;
    }
    if (field === 'TYPE' && type === 'SET' && value) {
      actions.push({ type, field, value });
      continue;
    }
    // Naming a bank account - directly, or a transfer's leg - files the row
    // under that account, which the web row (one account) can do.
    if ((field === 'BANK_NAME' || field === 'TRANSFER_FROM_ACCOUNT' || field === 'TRANSFER_TO_ACCOUNT') &&
      (type === 'SET' || type === 'CLEAR')) {
      actions.push({ type, field: 'ACCOUNT', value });
      continue;
    }
    // Anything else can't be represented without changing what the rule does.
    return refuse(`unsupported action "${type} ${field}"`);
  }
  if (!actions.length) return refuse('no actions');

  const enabled =
    input?.enabled === false ? false : input?.isActive == null ? true : Boolean(input.isActive);

  return {
    rule: createRule({
      name: input?.name,
      enabled,
      match: 'AND',
      conditions,
      actions,
      createdAt: input?.createdAt,
    }),
  };
}

/** Converts a rule from a phone backup into a web rule, or null when it can't be represented. */
export function ruleFromPhone(input) {
  return inspectPhoneRule(input).rule;
}

/** A rule's conditions in one line, for the list. */
export function describeConditions(rule) {
  const conditions = rule.conditions ?? [];
  if (!conditions.length) return 'No conditions';
  return conditions
    .map((condition, index) => {
      const field = RULE_FIELDS[condition.field]?.label ?? condition.field;
      const op = OP_LABELS[condition.op] ?? condition.op;
      const join = condition.join || rule.match || 'AND';
      const prefix = index === 0 ? '' : join === 'OR' ? ' or ' : ' and ';
      return `${prefix}${field} ${op} "${condition.value}"`;
    })
    .join('');
}
