/**
 * Data model for PennyWise Web, mirroring the app's entities closely enough
 * that a JSON backup round-trips cleanly and the UI speaks the same language.
 */

import { DEFAULT_CURRENCY, currencyMeta, toMinor } from './money.js';
import { toISODateTime, todayISODate } from './dates.js';

export const STATE_VERSION = 3;
export const STORAGE_KEY = 'pennywise.web.state.v3';

export const TX_TYPES = {
  EXPENSE: { label: 'Expense', plural: 'Expenses' },
  INCOME: { label: 'Income', plural: 'Income' },
  CREDIT: { label: 'Credit', plural: 'Credits' },
  TRANSFER: { label: 'Transfer', plural: 'Transfers' },
  INVESTMENT: { label: 'Investment', plural: 'Investments' },
};

export const TX_TYPE_KEYS = Object.keys(TX_TYPES);

/** Money that leaves the spendable pool (counts as spending). */
export const SPEND_TYPES = new Set(['EXPENSE', 'CREDIT']);

/** Money that arrives (counts as income). */
export const INCOME_TYPES = new Set(['INCOME']);

export function uid(prefix = '') {
  const random =
    typeof crypto !== 'undefined' && crypto.randomUUID
      ? crypto.randomUUID()
      : `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
  return prefix ? `${prefix}_${random}` : random;
}

export function nowISO() {
  return toISODateTime(new Date());
}

// --------------------------------------------------------------- categories

/**
 * The app's built-in categories (DefaultCategoryData.ALL) with an emoji and a
 * tone. Order matches the Android pickers: everyday spending first, income last.
 */
const BUILTIN_CATEGORY_SEEDS = [
  ['Groceries', '#5AC85A', '🛒', false],
  ['Food & Dining', '#FC8019', '🍽️', false],
  ['Transportation', '#37474F', '🚗', false],
  ['Bills & Utilities', '#4CAF50', '💡', false],
  ['Rent', '#7E57C2', '🏠', false],
  ['Shopping', '#FF9900', '🛍️', false],
  ['Healthcare', '#10847E', '🏥', false],
  ['Subscriptions', '#5C6BC0', '🔁', false],
  ['Entertainment', '#E50914', '🎬', false],
  ['Gifts', '#F9A825', '🎁', false],
  ['Charity', '#E57373', '❤️', false],
  ['Travel', '#00BCD4', '✈️', false],
  ['Education', '#673AB7', '🎓', false],
  ['Personal Care', '#6A4C93', '💇', false],
  ['Fitness', '#FF3278', '🏋️', false],
  ['Mobile', '#2A3890', '📱', false],
  ['Insurance', '#0066CC', '🛡️', false],
  ['Banking', '#004C8F', '🏦', false],
  ['Investments', '#00D09C', '📈', false],
  ['Others', '#757575', '📦', false],
  ['Salary', '#4CAF50', '💰', true],
  ['Freelance', '#1E88E5', '💼', true],
  ['Income', '#4CAF50', '💵', true],
];

export function builtinCategories() {
  return BUILTIN_CATEGORY_SEEDS.map(([name, color, emoji, isIncome]) => ({
    id: `cat_${name.toLowerCase().replace(/[^a-z0-9]+/g, '_')}`,
    name,
    color,
    emoji,
    isIncome,
    builtIn: true,
  }));
}

export const UNCATEGORIZED = 'Others';
export const TRANSFER_CATEGORY = 'Transfer';
export const INVESTMENT_CATEGORY = 'Investments';

export function categoryByName(state, name) {
  return (state.categories ?? []).find((c) => c.name === name) ?? null;
}

export function categoryEmoji(state, name) {
  if (name === TRANSFER_CATEGORY) return '⇄';
  if (name === INVESTMENT_CATEGORY) return '📈';
  return categoryByName(state, name)?.emoji ?? '📦';
}

export function categoryColor(state, name) {
  if (name === TRANSFER_CATEGORY) return '#303F9F';
  return categoryByName(state, name)?.color ?? '#757575';
}

// -------------------------------------------------------------- transactions

/**
 * Builds a transaction from user input.
 * `amount` may be a major-unit number/string; it becomes integer minor units.
 */
export function createTransaction(input) {
  const currency = String(input.currency || DEFAULT_CURRENCY).toUpperCase();
  currencyMeta(currency); // validates the shape, unknown codes still work
  const type = TX_TYPE_KEYS.includes(input.type) ? input.type : 'EXPENSE';
  let amountMinor = input.amountMinor;
  if (amountMinor == null) amountMinor = toMinor(input.amount ?? 0, currency);
  amountMinor = Math.round(Math.abs(Number(amountMinor) || 0));
  if (!amountMinor) throw new Error('Enter an amount greater than zero.');
  const dateTime = input.dateTime || nowISO();
  return {
    id: input.id || uid('tx'),
    amountMinor,
    currency,
    type,
    merchant: String(input.merchant ?? '').trim() || 'Unknown',
    category:
      input.category ||
      (type === 'TRANSFER' ? TRANSFER_CATEGORY : type === 'INVESTMENT' ? INVESTMENT_CATEGORY : UNCATEGORIZED),
    dateTime,
    accountId: input.accountId ?? null,
    note: String(input.note ?? '').trim(),
    tags: Array.isArray(input.tags) ? input.tags.filter(Boolean) : parseTags(input.tags),
    // The message this row came from, kept so it can be read back while editing.
    smsBody: String(input.smsBody ?? ''),
    smsSender: String(input.smsSender ?? ''),
    source: input.source || 'MANUAL',
    reimbursable: Boolean(input.reimbursable),
    reimbursed: Boolean(input.reimbursed),
    goalId: input.goalId ?? null,
    billId: input.billId ?? null,
    createdAt: input.createdAt || nowISO(),
    updatedAt: nowISO(),
  };
}

export function parseTags(value) {
  if (!value) return [];
  const list = Array.isArray(value) ? value : String(value).split(',');
  return [...new Set(list.map((tag) => String(tag).trim()).filter(Boolean))];
}

/** The signed effect of a transaction on a net figure (spending is negative). */
export function signedMinor(tx) {
  if (SPEND_TYPES.has(tx.type)) return -Math.abs(tx.amountMinor);
  if (INCOME_TYPES.has(tx.type)) return Math.abs(tx.amountMinor);
  return 0;
}

export function txTypeClass(type) {
  switch (type) {
    case 'INCOME':
      return 'income';
    case 'EXPENSE':
      return 'expense';
    case 'CREDIT':
      return 'credit';
    case 'TRANSFER':
      return 'transfer';
    case 'INVESTMENT':
      return 'investment';
    default:
      return 'neutral';
  }
}

/** "+" income, "-" spending, nothing for money merely moved. */
export function txSign(type) {
  if (type === 'INCOME') return '+';
  if (type === 'EXPENSE' || type === 'CREDIT') return '-';
  return '';
}

// ------------------------------------------------------------------- budgets

export function createBudget(input) {
  const currency = String(input.currency || DEFAULT_CURRENCY).toUpperCase();
  const limitMinor = input.limitMinor ?? toMinor(input.limit ?? 0, currency);
  if (!limitMinor || limitMinor <= 0) throw new Error('Enter a budget limit greater than zero.');
  return {
    id: input.id || uid('budget'),
    name: String(input.name || '').trim() || 'Budget',
    categoryNames: Array.isArray(input.categoryNames) ? [...new Set(input.categoryNames)] : [],
    limitMinor: Math.round(limitMinor),
    currency,
    period: input.period || 'MONTHLY',
    createdAt: input.createdAt || nowISO(),
  };
}

// --------------------------------------------------------------------- goals

export function createGoal(input) {
  const currency = String(input.currency || DEFAULT_CURRENCY).toUpperCase();
  const targetMinor = input.targetMinor ?? toMinor(input.target ?? 0, currency);
  if (!targetMinor || targetMinor <= 0) throw new Error('Enter a target greater than zero.');
  return {
    id: input.id || uid('goal'),
    name: String(input.name || '').trim() || 'New goal',
    emoji: input.emoji || '🎯',
    targetMinor: Math.round(targetMinor),
    savedMinor: Math.round(Number(input.savedMinor) || 0),
    currency,
    deadline: input.deadline || null,
    createdAt: input.createdAt || nowISO(),
  };
}

// --------------------------------------------------------------------- bills

export function createBill(input) {
  const currency = String(input.currency || DEFAULT_CURRENCY).toUpperCase();
  return {
    id: input.id || uid('bill'),
    name: String(input.name || '').trim() || 'New bill',
    emoji: input.emoji || '🧾',
    amountMinor: Math.round(input.amountMinor ?? toMinor(input.amount ?? 0, currency)),
    currency,
    cycle: input.cycle || 'MONTHLY',
    nextDue: input.nextDue || todayISODate(),
    category: input.category || 'Bills & Utilities',
    autoPay: Boolean(input.autoPay),
    createdAt: input.createdAt || nowISO(),
  };
}

// -------------------------------------------------------------------- rules

/**
 * A Smart Rule (docs/rules.md on the mobile app): conditions are combined
 * with AND/OR; actions are an ordered list applied in order, as the phone
 * stores them ({type, field, value}).
 */
function normalizeActionList(actions) {
  if (Array.isArray(actions)) {
    return actions
      .filter((action) => action && (action.type || action.actionType))
      .map((action) => {
        const type = String(action.type ?? action.actionType).toUpperCase();
        return {
          type,
          field: type === 'BLOCK' ? 'CATEGORY' : String(action.field ?? '').toUpperCase(),
          value: String(action.value ?? ''),
        };
      });
  }
  // Older web rules kept actions as one object; so does the phone's legacy shape.
  if (actions && typeof actions === 'object') {
    const out = [];
    if (actions.setCategory) out.push({ type: 'SET', field: 'CATEGORY', value: String(actions.setCategory) });
    if (actions.setType) out.push({ type: 'SET', field: 'TYPE', value: String(actions.setType) });
    for (const tag of parseTags(actions.addTags)) out.push({ type: 'ADD_TAG', field: 'TAGS', value: tag });
    for (const tag of parseTags(actions.removeTags)) out.push({ type: 'REMOVE_TAG', field: 'TAGS', value: tag });
    if (actions.block) out.push({ type: 'BLOCK', field: 'CATEGORY', value: '' });
    if (actions.category) out.push({ type: 'SET', field: 'CATEGORY', value: String(actions.category) });
    if (actions.transactionType) out.push({ type: 'SET', field: 'TYPE', value: String(actions.transactionType) });
    return out;
  }
  return [];
}

export function createRule(input) {
  return {
    id: input.id || uid('rule'),
    name: String(input.name || '').trim() || 'Rule',
    enabled: input.enabled !== false,
    match: input.match === 'OR' ? 'OR' : 'AND',
    conditions: (Array.isArray(input.conditions) ? input.conditions : [])
      .filter((condition) => condition && condition.field && condition.op)
      .map((condition) => ({
        field: String(condition.field),
        op: String(condition.op),
        value: String(condition.value ?? ''),
        // Per-condition join, as the phone stores logicalOperator. Older web
        // rules only had rule.match, which migrates here.
        join: (condition.join || input.match) === 'OR' ? 'OR' : 'AND',
      })),
    actions: normalizeActionList(input.actions),
    createdAt: input.createdAt || nowISO(),
  };
}

// ------------------------------------------------------------------ accounts

export function createAccount(input) {
  return {
    id: input.id || uid('acct'),
    bankName: String(input.bankName || '').trim() || 'Account',
    last4: String(input.last4 || '').replace(/\D/g, '').slice(-4).padStart(4, '0'),
    currency: String(input.currency || DEFAULT_CURRENCY).toUpperCase(),
    balanceMinor: input.balanceMinor == null ? null : Math.round(input.balanceMinor),
    // The balance at the start of openingAsOf, before that day's rows. When
    // set, the current balance is derived from it plus this account's
    // transactions instead of being a hand-kept figure.
    openingBalanceMinor: input.openingBalanceMinor == null ? null : Math.round(input.openingBalanceMinor),
    openingAsOf: input.openingAsOf || null,
    color: input.color || '#1565C0',
    createdAt: input.createdAt || nowISO(),
  };
}

// ------------------------------------------------------------------ settings

export function defaultSettings() {
  return {
    theme: 'system', // system | light | dark
    amoled: false,
    currency: DEFAULT_CURRENCY,
    locale: 'en-IN',
    hideAmounts: false,
    userName: '',
    navStyle: 'floating', // floating | normal
    showNavLabels: false,
  };
}

// -------------------------------------------------------------------- state

export function defaultState() {
  return {
    version: STATE_VERSION,
    transactions: [],
    categories: builtinCategories(),
    budgets: [],
    goals: [],
    bills: [],
    accounts: [],
    rules: [],
    chat: [],
    settings: defaultSettings(),
    meta: {
      createdAt: nowISO(),
      updatedAt: nowISO(),
    },
  };
}

/**
 * Brings any loaded/imported state up to the current shape without losing
 * data: every collection exists, every entity has its required fields, and the
 * built-in categories are present (as addMissingBuiltins does on Android).
 */
export function normalizeState(raw) {
  const base = defaultState();
  if (!raw || typeof raw !== 'object') return base;

  const categories = [];
  const seen = new Set();
  for (const cat of Array.isArray(raw.categories) ? raw.categories : []) {
    if (!cat || typeof cat !== 'object' || !cat.name) continue;
    const name = String(cat.name).trim();
    if (!name || seen.has(name.toLowerCase())) continue;
    seen.add(name.toLowerCase());
    categories.push({
      id: cat.id || uid('cat'),
      name,
      color: cat.color || '#757575',
      emoji: cat.emoji || '📦',
      isIncome: Boolean(cat.isIncome),
      builtIn: Boolean(cat.builtIn),
    });
  }
  for (const builtin of builtinCategories()) {
    if (!seen.has(builtin.name.toLowerCase())) categories.push(builtin);
  }

  const transactions = (Array.isArray(raw.transactions) ? raw.transactions : [])
    .filter((tx) => tx && tx.amountMinor != null && tx.dateTime)
    .map((tx) => ({
      id: tx.id || uid('tx'),
      amountMinor: Math.round(Math.abs(Number(tx.amountMinor) || 0)),
      currency: String(tx.currency || DEFAULT_CURRENCY).toUpperCase(),
      type: TX_TYPE_KEYS.includes(tx.type) ? tx.type : 'EXPENSE',
      merchant: tx.merchant || 'Unknown',
      category: tx.category || UNCATEGORIZED,
      dateTime: tx.dateTime,
      accountId: tx.accountId ?? null,
      note: tx.note || '',
      tags: parseTags(tx.tags),
      smsBody: tx.smsBody || '',
      smsSender: tx.smsSender || '',
      source: tx.source || 'IMPORT',
      reimbursable: Boolean(tx.reimbursable),
      reimbursed: Boolean(tx.reimbursed),
      goalId: tx.goalId ?? null,
      billId: tx.billId ?? null,
      createdAt: tx.createdAt || tx.dateTime,
      updatedAt: tx.updatedAt || tx.dateTime,
    }))
    .filter((tx) => tx.amountMinor > 0);

  const budgets = (Array.isArray(raw.budgets) ? raw.budgets : [])
    .filter((b) => b && b.limitMinor > 0)
    .map((b) => ({
      id: b.id || uid('budget'),
      name: b.name || 'Budget',
      categoryNames: Array.isArray(b.categoryNames) ? b.categoryNames.filter(Boolean) : [],
      limitMinor: Math.round(b.limitMinor),
      currency: String(b.currency || DEFAULT_CURRENCY).toUpperCase(),
      period: b.period || 'MONTHLY',
      createdAt: b.createdAt || nowISO(),
    }));

  const goals = (Array.isArray(raw.goals) ? raw.goals : [])
    .filter((g) => g && g.targetMinor > 0)
    .map((g) => ({
      id: g.id || uid('goal'),
      name: g.name || 'Goal',
      emoji: g.emoji || '🎯',
      targetMinor: Math.round(g.targetMinor),
      savedMinor: Math.round(Number(g.savedMinor) || 0),
      currency: String(g.currency || DEFAULT_CURRENCY).toUpperCase(),
      deadline: g.deadline || null,
      createdAt: g.createdAt || nowISO(),
    }));

  const bills = (Array.isArray(raw.bills) ? raw.bills : [])
    .filter((b) => b && b.name)
    .map((b) => ({
      id: b.id || uid('bill'),
      name: b.name,
      emoji: b.emoji || '🧾',
      amountMinor: Math.round(Number(b.amountMinor) || 0),
      currency: String(b.currency || DEFAULT_CURRENCY).toUpperCase(),
      cycle: b.cycle || 'MONTHLY',
      nextDue: b.nextDue || todayISODate(),
      category: b.category || 'Bills & Utilities',
      autoPay: Boolean(b.autoPay),
      createdAt: b.createdAt || nowISO(),
    }));

  const accounts = (Array.isArray(raw.accounts) ? raw.accounts : [])
    .filter((a) => a && a.bankName)
    .map((a) => ({
      id: a.id || uid('acct'),
      bankName: a.bankName,
      last4: String(a.last4 || '0000').slice(-4),
      currency: String(a.currency || DEFAULT_CURRENCY).toUpperCase(),
      balanceMinor: a.balanceMinor == null ? null : Math.round(a.balanceMinor),
      openingBalanceMinor: a.openingBalanceMinor == null ? null : Math.round(a.openingBalanceMinor),
      openingAsOf: a.openingAsOf || null,
      color: a.color || '#1565C0',
      createdAt: a.createdAt || nowISO(),
    }));

  const rules = (Array.isArray(raw.rules) ? raw.rules : [])
    .filter((rule) => rule && rule.name)
    .map((rule) => createRule(rule));

  const chat = (Array.isArray(raw.chat) ? raw.chat : [])
    .filter((m) => m && m.text)
    .slice(-100)
    .map((m) => ({
      id: m.id || uid('msg'),
      role: m.role === 'user' ? 'user' : 'assistant',
      text: String(m.text),
      at: m.at || nowISO(),
    }));

  return {
    version: STATE_VERSION,
    transactions,
    categories,
    budgets,
    goals,
    bills,
    accounts,
    rules,
    chat,
    settings: { ...defaultSettings(), ...(raw.settings && typeof raw.settings === 'object' ? raw.settings : {}) },
    meta: { ...base.meta, ...(raw.meta && typeof raw.meta === 'object' ? raw.meta : {}) },
  };
}
