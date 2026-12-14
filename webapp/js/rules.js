/**
 * Smart Rules for the web port, following the mobile app's model
 * (docs/rules.md): conditions on a transaction's fields, folded left to right
 * with each condition's own AND/OR (as SharedRuleEvaluator does), and actions
 * that change or block it.
 */

import { fromMinor, parseAmount } from './money.js';
import { createRule } from './models.js';

export const RULE_FIELDS = {
  MERCHANT: { label: 'Merchant', ops: ['CONTAINS', 'EQUALS', 'NOT_EQUALS', 'STARTS_WITH'] },
  CATEGORY: { label: 'Category', ops: ['CONTAINS', 'EQUALS', 'NOT_EQUALS', 'STARTS_WITH'] },
  NARRATION: { label: 'Note', ops: ['CONTAINS', 'EQUALS', 'NOT_EQUALS', 'STARTS_WITH'] },
  SMS_TEXT: { label: 'SMS text', ops: ['CONTAINS', 'EQUALS', 'NOT_EQUALS', 'STARTS_WITH'] },
  BANK_NAME: { label: 'Bank name', ops: ['CONTAINS', 'EQUALS', 'NOT_EQUALS', 'STARTS_WITH'] },
  TYPE: { label: 'Type', ops: ['EQUALS', 'NOT_EQUALS'], type: true },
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
};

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

  if (RULE_FIELDS[field]?.date || RULE_FIELDS[field]?.time || field === 'TRANSACTION_HOUR' ||
    field === 'TRANSACTION_DAY_OF_WEEK' || field === 'TRANSACTION_DAY_OF_MONTH') {
    const actual = calendarActual(field, calendarParts(tx.dateTime));
    const parts = op === 'IN' ? expected.split(',') : [expected];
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

/**
 * Runs every enabled rule over [tx], in order.
 * @returns {{ blocked: boolean, ruleIds: string[],
 *   patch: { category?: string, type?: string, addTags: string[], removeTags: string[] } }}
 */
export function runRules(rules, tx, state) {
  const result = { blocked: false, ruleIds: [], patch: { addTags: [], removeTags: [] } };
  for (const rule of rules ?? []) {
    if (!rule.enabled) continue;
    if (!ruleMatches(rule, tx, state)) continue;
    result.ruleIds.push(rule.id);
    const actions = rule.actions ?? {};
    if (actions.block) result.blocked = true;
    if (actions.setCategory) result.patch.category = actions.setCategory;
    if (actions.setType) result.patch.type = actions.setType;
    result.patch.addTags.push(...(actions.addTags ?? []));
    result.patch.removeTags.push(...(actions.removeTags ?? []));
  }
  return result;
}

/** The transaction after a rule run: patched fields, or null when blocked. */
export function applyRuleResult(tx, outcome) {
  if (outcome.blocked) return null;
  const { category, type, addTags, removeTags } = outcome.patch;
  if (!category && !type && !addTags.length && !removeTags.length) return tx;
  const tags = new Set(tx.tags ?? []);
  for (const tag of addTags) tags.add(tag);
  for (const tag of removeTags) tags.delete(tag);
  return {
    ...tx,
    category: category || tx.category,
    type: type || tx.type,
    tags: [...tags],
  };
}

function parseJson(value) {
  if (Array.isArray(value)) return value;
  try {
    const parsed = JSON.parse(value ?? '[]');
    return Array.isArray(parsed) ? parsed : null;
  } catch {
    return null;
  }
}

/**
 * Converts a rule from a phone backup (conditions/actions as JSON, either a
 * string or already parsed) into a web rule. Mirrors what the mobile evaluator
 * accepts, so every rule it can run is imported; a rule with something it
 * can't represent is skipped rather than narrowed.
 */
export function ruleFromPhone(input) {
  const conditions = parseJson(input?.conditions);
  const actions = parseJson(input?.actions);
  if (!conditions?.length || !actions?.length) return null;

  const mapped = [];
  for (const [index, condition] of conditions.entries()) {
    const field = String(condition?.field ?? '').toUpperCase();
    const op = String(condition?.operator ?? '').toUpperCase();
    if (!RULE_FIELDS[field]?.ops.includes(op)) return null;
    const join = index === 0 ? 'AND' : String(condition?.logicalOperator ?? 'AND').toUpperCase();
    if (join !== 'AND' && join !== 'OR') return null;
    mapped.push({ field, op, value: String(condition?.value ?? ''), join });
  }

  const result = { setCategory: '', setType: '', addTags: [], removeTags: [], block: false };
  for (const action of actions) {
    const type = String(action?.actionType ?? '').toUpperCase();
    const field = String(action?.field ?? '').toUpperCase();
    const value = String(action?.value ?? '').trim();
    if (type === 'SET' && field === 'CATEGORY' && value) result.setCategory = value;
    else if (type === 'SET' && field === 'TYPE' && value) result.setType = value;
    else if (type === 'ADD_TAG' && value) result.addTags.push(value);
    else if (type === 'REMOVE_TAG' && value) result.removeTags.push(value);
    else if (type === 'BLOCK' && (field === 'CATEGORY' || !field)) result.block = true;
    else return null;
  }
  if (!result.setCategory && !result.setType && !result.addTags.length && !result.removeTags.length && !result.block) {
    return null;
  }

  return createRule({
    name: input?.name,
    enabled: input?.enabled !== false,
    match: 'AND',
    conditions: mapped,
    actions: result,
    createdAt: input?.createdAt,
  });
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
