/**
 * Reads the Android app's `.pennywisebackup` JSON into the web app's state.
 *
 * The phone writes `PennyWise Backup v1.x` (docs/backup-format.md): a wrapper
 * with `database` (raw Room entities, camelCase keys) and `preferences`. The
 * web app models a subset of that, so this adapter maps what it can and drops
 * the rest without failing the import. Amounts are BigDecimal strings and
 * timestamps ISO local date-times; both are converted here.
 */

import { toISODateTime } from './dates.js';
import { toMinor } from './money.js';
import { TX_TYPE_KEYS, builtinCategories, defaultState } from './models.js';
import { inspectPhoneRule } from './rules.js';

export const ANDROID_BACKUP_PREFIX = 'PennyWise Backup v';
export const ENCRYPTED_MAGIC = 'PWENC';

const text = (value) => (value == null ? '' : String(value));

const number = (value) => {
  if (value == null || value === '') return null;
  if (typeof value === 'number') return Number.isFinite(value) ? value : null;
  const parsed = Number(String(value).replace(/,/g, '').trim());
  return Number.isFinite(parsed) ? parsed : null;
};

/** "2026-11-05T13:30:00" (or epoch millis) -> "2026-11-05T13:30" local. */
export function toLocalDateTime(value) {
  if (value == null || value === '') return null;
  if (typeof value === 'number') return toISODateTime(new Date(value));
  const raw = String(value).trim();
  if (/^\d{4}-\d{2}-\d{2}$/.test(raw)) return `${raw}T00:00`;
  // Trim nanosecond precision Date cannot parse.
  const cleaned = raw.replace(/(\.\d{3})\d+/, '$1');
  const date = new Date(cleaned);
  return Number.isNaN(date.getTime()) ? null : toISODateTime(date);
}

/** "2027-03-31" (or a full timestamp) -> "2027-03-31". */
export function toLocalDate(value) {
  if (value == null || value === '') return null;
  const raw = String(value).trim();
  const match = raw.match(/^(\d{4})-(\d{2})-(\d{2})/);
  return match ? `${match[1]}-${match[2]}-${match[3]}` : null;
}

export function isAndroidBackup(parsed) {
  return Boolean(
    parsed &&
      typeof parsed === 'object' &&
      typeof parsed._format === 'string' &&
      parsed._format.startsWith(ANDROID_BACKUP_PREFIX),
  );
}

/** Encrypted exports start with the `PWENC` envelope magic (bytes, read as text). */
export function isEncryptedBackup(value) {
  if (value == null) return false;
  const head = typeof value === 'string' ? value.replace(/^\uFEFF/, '').trimStart().slice(0, 5) : '';
  return head === ENCRYPTED_MAGIC;
}

const normalizeType = (value) => {
  const upper = text(value).toUpperCase();
  return TX_TYPE_KEYS.includes(upper) ? upper : 'EXPENSE';
};

const last4 = (value) => text(value).replace(/\D/g, '').slice(-4);

// ---------------------------------------------------------------- categories

function mapCategories(rows) {
  const builtins = new Map(builtinCategories().map((category) => [category.name, category]));
  const out = [];
  for (const row of Array.isArray(rows) ? rows : []) {
    if (!row || !row.name) continue;
    const name = text(row.name).trim();
    if (!name) continue;
    const builtin = builtins.get(text(row.systemName) || name);
    const icon = text(row.icon).trim();
    out.push({
      id: row.id != null ? `cat_android_${row.id}` : `cat_android_${out.length}`,
      name,
      color: text(row.color) || builtin?.color || '#757575',
      // The entity's icon can be an emoji or empty; fall back to the built-in's.
      emoji: icon && icon.length <= 8 ? icon : builtin?.emoji || '📦',
      isIncome: Boolean(row.isIncome),
      builtIn: Boolean(row.isSystem) || Boolean(builtin),
    });
  }
  return out;
}

// ---------------------------------------------------------------- accounts

function mapAccounts(rows) {
  // account_balances keeps one row per change; the latest per account wins.
  const latest = new Map();
  for (const row of Array.isArray(rows) ? rows : []) {
    if (!row || !row.bankName) continue;
    const key = `${row.bankName}|${text(row.accountLast4)}`;
    const previous = latest.get(key);
    if (!previous || text(row.timestamp) >= text(previous.timestamp)) latest.set(key, row);
  }
  return [...latest.values()].map((row, index) => {
    const currency = text(row.currency) || 'INR';
    return {
      id: `acct_android_${index}`,
      bankName: text(row.bankName),
      last4: text(row.accountLast4).slice(-4) || '0000',
      currency,
      balanceMinor: row.balance == null ? null : toMinor(number(row.balance) ?? 0, currency),
      color: '#1565C0',
      createdAt: toLocalDateTime(row.timestamp) || undefined,
    };
  });
}

// ------------------------------------------------------------------ tags

function tagNamesByTransaction(database) {
  const tags = new Map();
  for (const tag of database.tags ?? []) {
    if (tag && tag.id != null) tags.set(tag.id, text(tag.name));
  }
  const byTx = new Map();
  for (const link of database.transaction_tag_cross_refs ?? []) {
    if (!link) continue;
    const txId = link.transactionId ?? link.transaction_id;
    const tagId = link.tagId ?? link.tag_id;
    const name = tags.get(tagId);
    if (txId == null || !name) continue;
    const list = byTx.get(txId) ?? [];
    list.push(name);
    byTx.set(txId, list);
  }
  return byTx;
}

// ------------------------------------------------------------ transactions

function mapTransactions(rows, { accounts, tagsByTx }) {
  const accountByKey = new Map(accounts.map((account) => [`${account.bankName}|${account.last4}`, account]));
  const transactions = [];
  let deleted = 0;
  for (const row of Array.isArray(rows) ? rows : []) {
    if (!row) continue;
    if (row.isDeleted) {
      deleted++;
      continue;
    }
    const currency = (text(row.currency) || 'INR').toUpperCase();
    const amount = Math.abs(number(row.amount) ?? 0);
    const dateTime = toLocalDateTime(row.dateTime);
    if (!amount || !dateTime) continue;
    const account = accountByKey.get(`${text(row.bankName)}|${last4(row.accountNumber)}`);
    const status = text(row.reimbursementStatus).toUpperCase();
    transactions.push({
      id: row.id != null ? `tx_android_${row.id}` : undefined,
      amountMinor: toMinor(amount, currency),
      currency,
      type: normalizeType(row.transactionType),
      merchant: text(row.merchantName).trim() || 'Unknown',
      category: text(row.category).trim() || 'Others',
      dateTime,
      accountId: account?.id ?? null,
      note: text(row.description),
      tags: tagsByTx.get(row.id) ?? [],
      smsBody: text(row.smsBody),
      smsSender: text(row.smsSender),
      source: 'ANDROID_BACKUP',
      reimbursable: status === 'PENDING' || status === 'REIMBURSED',
      reimbursed: status === 'REIMBURSED',
      createdAt: toLocalDateTime(row.createdAt) || dateTime,
      updatedAt: toLocalDateTime(row.updatedAt) || dateTime,
    });
  }
  return { transactions, deleted };
}

// ----------------------------------------------------------------- budgets

function mapBudgets(rows, links) {
  const categoriesByBudget = new Map();
  for (const link of Array.isArray(links) ? links : []) {
    if (!link || link.budgetId == null) continue;
    const list = categoriesByBudget.get(link.budgetId) ?? [];
    if (link.categoryName) list.push(text(link.categoryName));
    categoriesByBudget.set(link.budgetId, list);
  }
  return (Array.isArray(rows) ? rows : [])
    .filter((row) => row && row.isActive !== false)
    .map((row) => {
      const currency = (text(row.currency) || 'INR').toUpperCase();
      const limit = Math.abs(number(row.limitAmount) ?? 0);
      if (!limit) return null;
      return {
        id: row.id != null ? `budget_android_${row.id}` : undefined,
        name: text(row.name).trim() || 'Budget',
        categoryNames: row.includeAllCategories ? [] : [...new Set(categoriesByBudget.get(row.id) ?? [])],
        limitMinor: toMinor(limit, currency),
        currency,
        period: 'MONTHLY',
        createdAt: toLocalDateTime(row.createdAt) || undefined,
      };
    })
    .filter(Boolean);
}

// ------------------------------------------------------------------- goals

function mapGoals(rows, contributions) {
  const contributed = new Map();
  for (const row of Array.isArray(contributions) ? contributions : []) {
    if (!row || row.goalId == null) continue;
    contributed.set(row.goalId, (contributed.get(row.goalId) ?? 0) + (number(row.amount) ?? 0));
  }
  return (Array.isArray(rows) ? rows : [])
    .filter((row) => row && !row.isArchived)
    .map((row) => {
      const currency = (text(row.currency) || 'INR').toUpperCase();
      const target = Math.abs(number(row.targetAmount) ?? 0);
      if (!target) return null;
      const saved = Math.abs(number(row.alreadySaved) ?? 0) + (contributed.get(row.id) ?? 0);
      return {
        id: `goal_android_${text(row.uid) || row.id}`,
        name: text(row.name).trim() || 'Goal',
        emoji: '🎯',
        targetMinor: toMinor(target, currency),
        savedMinor: Math.max(0, toMinor(saved, currency)),
        currency,
        deadline: toLocalDate(row.dueDate),
        createdAt: toLocalDateTime(row.createdAt) || undefined,
      };
    })
    .filter(Boolean);
}

// ------------------------------------------------------------------- bills

const CYCLE_MAP = {
  weekly: 'WEEKLY',
  monthly: 'MONTHLY',
  quarterly: 'QUARTERLY',
  'semi-annual': 'QUARTERLY',
  semiannual: 'QUARTERLY',
  annual: 'YEARLY',
  yearly: 'YEARLY',
};

function mapSubscriptions(rows, today) {
  return (Array.isArray(rows) ? rows : [])
    .filter((row) => row && text(row.direction).toUpperCase() !== 'INCOME')
    .map((row) => {
      const currency = (text(row.currency) || 'INR').toUpperCase();
      const amount = Math.abs(number(row.amount) ?? 0);
      if (!amount) return null;
      return {
        id: row.id != null ? `bill_android_${row.id}` : undefined,
        name: text(row.merchantName).trim() || 'Bill',
        emoji: '🧾',
        amountMinor: toMinor(amount, currency),
        currency,
        cycle: CYCLE_MAP[text(row.billingCycle).toLowerCase()] ?? 'MONTHLY',
        nextDue: toLocalDate(row.nextPaymentDate) || today,
        category: text(row.category) || 'Bills & Utilities',
        autoPay: false,
        createdAt: toLocalDateTime(row.createdAt) || undefined,
      };
    })
    .filter(Boolean);
}

// ------------------------------------------------------------------- rules

/**
 * transaction_rules rows -> web rules, with the rules that can't be
 * represented kept by name and reason so the user can review them.
 */
export function mapPhoneRules(rows, { conditionsKey = 'conditions', actionsKey = 'actions' } = {}) {
  const rules = [];
  const skippedRules = [];
  for (const row of Array.isArray(rows) ? rows : []) {
    if (!row) continue;
    const { rule, reason } = inspectPhoneRule({
      name: text(row.name),
      conditions: row[conditionsKey],
      actions: row[actionsKey],
      enabled: row.isActive !== false,
      createdAt: toLocalDateTime(row.createdAt ?? row.createdAtEpochMillis),
    });
    if (rule) rules.push(rule);
    else skippedRules.push({ name: text(row.name) || 'Untitled rule', reason });
  }
  return { rules, skipped: skippedRules.length, skippedRules };
}

// ---------------------------------------------------------------- settings

function mapSettings(preferences) {
  const settings = {};
  const snapshot = preferences?.settings ?? {};
  const strings = snapshot.strings ?? {};
  const booleans = snapshot.booleans ?? {};

  if (strings.user_name) settings.userName = text(strings.user_name);
  const currencyKey = Object.keys(strings).find((key) => /currency/i.test(key) && strings[key]);
  if (currencyKey) settings.currency = text(strings[currencyKey]).toUpperCase().slice(0, 3);

  const dark = booleans.dark_theme_enabled ?? preferences?.theme?.is_dark_theme_enabled;
  if (dark != null) settings.theme = dark ? 'dark' : 'light';
  const amoled = booleans.is_amoled_mode;
  if (amoled != null) settings.amoled = Boolean(amoled);
  return settings;
}

// ------------------------------------------------------------------- entry

/**
 * Converts an Android backup object into web state plus counts for the
 * "what was restored" message.
 * @returns {{ state: object, counts: Record<string, number> }}
 */
export function androidBackupToState(backup) {
  const database = backup.database && typeof backup.database === 'object' ? backup.database : {};
  const accounts = mapAccounts(database.account_balances);
  const tagsByTx = tagNamesByTransaction(database);
  const { transactions, deleted } = mapTransactions(database.transactions, { accounts, tagsByTx });
  const budgets = mapBudgets(database.budgets, database.budget_categories);
  const goals = mapGoals(database.goals, database.goal_contributions);
  const today = new Date().toISOString().slice(0, 10);
  const bills = mapSubscriptions(database.subscriptions, today);
  const categories = mapCategories(database.categories);
  const { rules, skipped: rulesSkipped, skippedRules } = mapPhoneRules(database.rules);
  const settings = mapSettings(backup.preferences);

  const state = {
    ...defaultState(),
    transactions,
    categories,
    budgets,
    goals,
    bills,
    accounts,
    rules,
    settings: { ...defaultState().settings, ...settings },
  };

  return {
    state,
    counts: {
      sourceTransactions: Array.isArray(database.transactions) ? database.transactions.length : 0,
      transactions: transactions.length,
      deleted,
      categories: categories.length,
      budgets: budgets.length,
      goals: goals.length,
      bills: bills.length,
      accounts: accounts.length,
      rules: rules.length,
      rulesSkipped,
    },
    skippedRules,
  };
}
