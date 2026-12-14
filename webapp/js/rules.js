/**
 * Smart Rules for the web port, following the mobile app's model
 * (docs/rules.md): conditions on a transaction's fields, combined with AND or
 * OR, and actions that change or block it.
 */

import { fromMinor, parseAmount } from './money.js';
import { createRule } from './models.js';

export const RULE_FIELDS = {
  MERCHANT: { label: 'Merchant', ops: ['CONTAINS', 'EQUALS', 'STARTS_WITH'] },
  CATEGORY: { label: 'Category', ops: ['CONTAINS', 'EQUALS', 'STARTS_WITH'] },
  NARRATION: { label: 'Note', ops: ['CONTAINS', 'EQUALS', 'STARTS_WITH'] },
  SMS_TEXT: { label: 'SMS text', ops: ['CONTAINS', 'EQUALS', 'STARTS_WITH'] },
  BANK_NAME: { label: 'Bank name', ops: ['CONTAINS', 'EQUALS'] },
  ACCOUNT: { label: 'Account', ops: ['EQUALS', 'NOT_EQUALS'], account: true },
  AMOUNT: { label: 'Amount', ops: ['EQUALS', 'GREATER_THAN', 'LESS_THAN'], number: true },
  TYPE: { label: 'Type', ops: ['EQUALS', 'NOT_EQUALS'], type: true },
};

export const RULE_FIELD_KEYS = Object.keys(RULE_FIELDS);

export const OP_LABELS = {
  EQUALS: 'is',
  NOT_EQUALS: 'is not',
  CONTAINS: 'contains',
  STARTS_WITH: 'starts with',
  GREATER_THAN: 'greater than',
  LESS_THAN: 'less than',
};

/** "BankName||1234", as the phone stores an account condition. */
export function accountKey(account) {
  return account ? `${account.bankName}||${account.last4}` : '';
}

function accountOf(state, tx) {
  return (state.accounts ?? []).find((account) => account.id === tx.accountId) ?? null;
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
    case 'AMOUNT':
      return fromMinor(tx.amountMinor ?? 0, tx.currency || 'INR');
    case 'TYPE':
      return tx.type ?? '';
    default:
      return '';
  }
}

/** Whether one condition holds for [tx]. */
export function conditionMatches(condition, tx, state) {
  const actual = fieldValue(condition.field, tx, state);
  const expected = String(condition.value ?? '');
  if (!expected && condition.op !== 'EQUALS' && condition.op !== 'NOT_EQUALS') return false;

  const text = (value) => String(value ?? '').toLowerCase();
  switch (condition.op) {
    case 'CONTAINS':
      return text(actual).includes(text(expected));
    case 'EQUALS':
      if (condition.field === 'AMOUNT') {
        const value = parseAmount(expected);
        return value != null && Math.abs(Number(actual) - value) < 0.005;
      }
      if (condition.field === 'ACCOUNT' || condition.field === 'TYPE') return text(actual) === text(expected);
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

/** A rule fires only when it has at least one condition. */
export function ruleMatches(rule, tx, state) {
  const conditions = rule.conditions ?? [];
  if (!conditions.length) return false;
  if (rule.match === 'OR') return conditions.some((condition) => conditionMatches(condition, tx, state));
  return conditions.every((condition) => conditionMatches(condition, tx, state));
}

/**
 * Runs every enabled rule over [tx], in order.
 * @returns {{ blocked: boolean, ruleIds: string[],
 *   patch: { category?: string, addTags: string[], removeTags: string[] } }}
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
    result.patch.addTags.push(...(actions.addTags ?? []));
    result.patch.removeTags.push(...(actions.removeTags ?? []));
  }
  return result;
}

/** The transaction after a rule run: patched category/tags, or null when blocked. */
export function applyRuleResult(tx, outcome) {
  if (outcome.blocked) return null;
  const { category, addTags, removeTags } = outcome.patch;
  if (!category && !addTags.length && !removeTags.length) return tx;
  const tags = new Set(tx.tags ?? []);
  for (const tag of addTags) tags.add(tag);
  for (const tag of removeTags) tags.delete(tag);
  return {
    ...tx,
    category: category || tx.category,
    tags: [...tags],
  };
}

const SUPPORTED_OPS = new Set(['EQUALS', 'NOT_EQUALS', 'CONTAINS', 'STARTS_WITH', 'GREATER_THAN', 'LESS_THAN']);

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
 * string or already parsed) into a web rule, or null when it can't be
 * represented faithfully: a condition or action the web engine doesn't have
 * would change what the rule does, so it is skipped instead of narrowed.
 *
 * @param {{ name?: string, conditions: string|object[], actions: string|object[],
 *   enabled?: boolean, createdAt?: string }} input
 */
export function ruleFromPhone(input) {
  const conditions = parseJson(input?.conditions);
  const actions = parseJson(input?.actions);
  if (!conditions?.length || !actions?.length) return null;

  const mapped = [];
  for (const condition of conditions) {
    const field = String(condition?.field ?? '').toUpperCase();
    const op = String(condition?.operator ?? '').toUpperCase();
    if (!RULE_FIELDS[field] || !SUPPORTED_OPS.has(op)) return null;
    mapped.push({ field, op, value: String(condition?.value ?? '') });
  }

  // One condition may be OR-ed with the rest on the phone; the web rule has a
  // single mode, so only a consistent rule is imported.
  const modes = new Set(conditions.map((condition) => String(condition?.logicalOperator ?? 'AND').toUpperCase()));
  if (modes.size > 1) return null;

  const result = { setCategory: '', addTags: [], removeTags: [], block: false };
  for (const action of actions) {
    const type = String(action?.actionType ?? '').toUpperCase();
    const field = String(action?.field ?? '').toUpperCase();
    const value = String(action?.value ?? '').trim();
    if (type === 'SET' && field === 'CATEGORY' && value) result.setCategory = value;
    else if (type === 'ADD_TAG' && value) result.addTags.push(value);
    else if (type === 'REMOVE_TAG' && value) result.removeTags.push(value);
    else if (type === 'BLOCK') result.block = true;
    else return null;
  }
  if (!result.setCategory && !result.addTags.length && !result.removeTags.length && !result.block) return null;

  return createRule({
    name: input?.name,
    enabled: input?.enabled !== false,
    match: modes.has('OR') ? 'OR' : 'AND',
    conditions: mapped,
    actions: result,
    createdAt: input?.createdAt,
  });
}

/** A rule's conditions in one line, for the list. */
export function describeConditions(rule) {
  const conditions = rule.conditions ?? [];
  if (!conditions.length) return 'No conditions';
  const join = rule.match === 'OR' ? ' or ' : ' and ';
  return conditions
    .map((condition) => {
      const field = RULE_FIELDS[condition.field]?.label ?? condition.field;
      const op = OP_LABELS[condition.op] ?? condition.op;
      return `${field} ${op} "${condition.value}"`;
    })
    .join(join);
}
