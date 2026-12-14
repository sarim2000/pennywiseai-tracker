/**
 * Reads the iPhone app's native `.pennywisebackup` JSON (BackupPayload in
 * iosApp/.../ExportImportManager.swift) into the web app's state.
 *
 * Shape: `{ version, exportDate, transactions, categories, budgets, accounts,
 * goals?, ... , preferences? }` with amounts already in minor units and times
 * as epoch millis. Fields the web app doesn't model are dropped.
 */

import { toISODateTime } from './dates.js';
import { TX_TYPE_KEYS, builtinCategories, defaultState } from './models.js';
import { inspectPhoneRule } from './rules.js';

const text = (value) => (value == null ? '' : String(value));

const number = (value) => {
  if (value == null || value === '') return null;
  const parsed = typeof value === 'number' ? value : Number(String(value).replace(/,/g, ''));
  return Number.isFinite(parsed) ? parsed : null;
};

const epochToDateTime = (millis) => {
  const value = number(millis);
  return value == null ? null : toISODateTime(new Date(value));
};

const epochToDate = (millis) => {
  const value = number(millis);
  if (value == null) return null;
  const date = new Date(value);
  const pad = (n) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
};

const normalizeType = (value) => {
  const upper = text(value).toUpperCase();
  return TX_TYPE_KEYS.includes(upper) ? upper : 'EXPENSE';
};

/** The iPhone payload carries `version` + `exportDate` at the top level (never `_format`). */
export function isIosBackup(parsed) {
  return Boolean(
    parsed &&
      typeof parsed === 'object' &&
      !parsed._format &&
      !parsed.state &&
      typeof parsed.version === 'number' &&
      parsed.version >= 1 &&
      parsed.exportDate != null &&
      (Array.isArray(parsed.transactions) || Array.isArray(parsed.categories)),
  );
}

function mapCategories(rows) {
  const builtins = new Map(builtinCategories().map((category) => [category.name, category]));
  return (Array.isArray(rows) ? rows : [])
    .filter((row) => row && row.name)
    .map((row, index) => {
      const name = text(row.name).trim();
      const builtin = builtins.get(name);
      return {
        id: `cat_ios_${index}`,
        name,
        color: text(row.colorHex) || builtin?.color || '#757575',
        emoji: builtin?.emoji || '📦',
        isIncome: Boolean(row.isIncome),
        builtIn: Boolean(row.isSystem) || Boolean(builtin),
      };
    });
}

function mapAccounts(rows) {
  return (Array.isArray(rows) ? rows : [])
    .filter((row) => row && row.bankName)
    .map((row, index) => ({
      id: `acct_ios_${index}`,
      bankName: text(row.bankName),
      last4: text(row.accountLast4).slice(-4) || '0000',
      currency: text(row.currency) || 'INR',
      balanceMinor: number(row.balanceMinor),
      color: '#1565C0',
      createdAt: epochToDateTime(row.lastUpdatedEpochMillis) || undefined,
    }));
}

function mapTransactions(rows, accounts) {
  const byKey = new Map(accounts.map((account) => [`${account.bankName}|${account.last4}`, account]));
  let skipped = 0;
  const transactions = [];
  for (const row of Array.isArray(rows) ? rows : []) {
    if (!row) continue;
    const dateTime = epochToDateTime(row.occurredAtEpochMillis);
    const amount = Math.abs(number(row.amountMinor) ?? 0);
    if (!dateTime || !amount) {
      skipped++;
      continue;
    }
    const account = byKey.get(`${text(row.bankName)}|${text(row.accountLast4).slice(-4)}`);
    const status = text(row.reimbursementStatus).toUpperCase();
    transactions.push({
      id: row.uid ? `tx_ios_${row.uid}` : undefined,
      amountMinor: amount,
      currency: (text(row.currency) || 'INR').toUpperCase(),
      type: normalizeType(row.transactionType),
      merchant: text(row.merchantName).trim() || 'Unknown',
      category: text(row.category).trim() || 'Others',
      dateTime,
      accountId: account?.id ?? null,
      note: text(row.note),
      tags: Array.isArray(row.tags) ? row.tags.map(String) : [],
      source: 'IOS_BACKUP',
      reimbursable: status === 'PENDING' || status === 'REIMBURSED',
      reimbursed: status === 'REIMBURSED',
      createdAt: dateTime,
      updatedAt: dateTime,
    });
  }
  return { transactions, skipped };
}

function mapBudgets(rows) {
  return (Array.isArray(rows) ? rows : [])
    .filter((row) => row && row.isActive !== false)
    .map((row) => {
      const limit = Math.abs(number(row.limitMinor) ?? 0);
      if (!limit) return null;
      const names = (row.categoryBreakdowns ?? []).map((part) => text(part?.categoryName)).filter(Boolean);
      return {
        name: text(row.name).trim() || 'Budget',
        categoryNames: [...new Set(names)],
        limitMinor: limit,
        currency: (text(row.currency) || 'INR').toUpperCase(),
        period: 'MONTHLY',
        createdAt: undefined,
      };
    })
    .filter(Boolean);
}

function mapGoals(rows) {
  return (Array.isArray(rows) ? rows : [])
    .filter((row) => row && !row.isArchived)
    .map((row) => {
      const target = Math.abs(number(row.targetMinor) ?? 0);
      if (!target) return null;
      const contributed = (row.contributions ?? []).reduce((sum, part) => sum + (number(part?.amountMinor) ?? 0), 0);
      return {
        id: `goal_ios_${text(row.uid) || target}`,
        name: text(row.name).trim() || 'Goal',
        emoji: '🎯',
        targetMinor: target,
        savedMinor: Math.max(0, Math.abs(number(row.alreadySavedMinor) ?? 0) + contributed),
        currency: (text(row.currency) || 'INR').toUpperCase(),
        deadline: epochToDate(row.dueEpochMillis),
        createdAt: epochToDateTime(row.createdAtEpochMillis) || undefined,
      };
    })
    .filter(Boolean);
}

function mapRules(rows) {
  const rules = [];
  const skippedRules = [];
  for (const row of Array.isArray(rows) ? rows : []) {
    if (!row) continue;
    const { rule, reason } = inspectPhoneRule({
      name: text(row.name),
      conditions: row.conditionsJson,
      actions: row.actionsJson,
      enabled: row.isActive !== false,
      createdAt: epochToDateTime(row.createdAtEpochMillis),
    });
    if (rule) rules.push(rule);
    else skippedRules.push({ name: text(row.name) || 'Untitled rule', reason });
  }
  return { rules, skipped: skippedRules.length, skippedRules };
}

function mapSettings(preferences) {
  const prefs = preferences && typeof preferences === 'object' ? preferences : {};
  const settings = {};
  if (prefs.displayCurrency) settings.currency = text(prefs.displayCurrency).toUpperCase().slice(0, 3);
  if (['system', 'light', 'dark'].includes(prefs.theme)) settings.theme = prefs.theme;
  if (prefs.amoled != null) settings.amoled = Boolean(prefs.amoled);
  if (prefs.hidesAmounts != null) settings.hideAmounts = Boolean(prefs.hidesAmounts);
  return settings;
}

/** @returns {{ state: object, counts: Record<string, number> }} */
export function iosBackupToState(payload) {
  const accounts = mapAccounts(payload.accounts);
  const { transactions, skipped } = mapTransactions(payload.transactions, accounts);
  const categories = mapCategories(payload.categories);
  const budgets = mapBudgets(payload.budgets);
  const goals = mapGoals(payload.goals);
  const { rules, skipped: rulesSkipped, skippedRules } = mapRules(payload.extras?.rules);

  const state = {
    ...defaultState(),
    transactions,
    categories,
    budgets,
    goals,
    accounts,
    rules,
    settings: { ...defaultState().settings, ...mapSettings(payload.preferences) },
  };

  return {
    state,
    counts: {
      sourceTransactions: Array.isArray(payload.transactions) ? payload.transactions.length : 0,
      transactions: transactions.length,
      deleted: 0,
      skipped,
      categories: categories.length,
      budgets: budgets.length,
      goals: goals.length,
      bills: 0,
      accounts: accounts.length,
      rules: rules.length,
      rulesSkipped,
    },
    skippedRules,
  };
}
