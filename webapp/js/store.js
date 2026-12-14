/**
 * The single app store: state, actions, persistence and subscriptions.
 * Screens render from `getState()`, call actions, and are re-rendered by the
 * router on change. No framework, no hidden magic.
 */

import {
  STATE_VERSION,
  createAccount,
  createBill,
  createBudget,
  createGoal,
  createRule,
  createTransaction,
  defaultSettings,
  defaultState,
  normalizeState,
  nowISO,
  parseTags,
  uid,
} from './models.js';
import { applyRuleResult, runRules } from './rules.js';
import { androidBackupToState, isAndroidBackup, isEncryptedBackup } from './android-backup.js';
import { createTransactionMatcher } from './duplicates.js';
import { iosBackupToState, isIosBackup } from './ios-backup.js';
import { demoState } from './seed.js';
import { memoryAdapter } from './storage.js';

export function createStore(adapter = memoryAdapter(), options = {}) {
  let state = normalizeState(adapter.load());
  const listeners = new Set();

  const getState = () => state;

  function subscribe(listener) {
    listeners.add(listener);
    return () => listeners.delete(listener);
  }

  function commit(next, { persist = true, silent = false } = {}) {
    state = next;
    state.meta = { ...state.meta, updatedAt: nowISO() };
    if (persist) adapter.save(state);
    if (!silent) for (const listener of [...listeners]) listener(state);
    return state;
  }

  function mutate(fn, options = {}) {
    const draft = structuredClone(state);
    const result = fn(draft);
    commit(draft, options);
    return result;
  }

  // ------------------------------------------------------------ transactions

  function addTransaction(input) {
    const tx = createTransaction(input);
    mutate((draft) => {
      draft.transactions.unshift(tx);
    });
    return tx;
  }

  function updateTransaction(id, patch) {
    let updated = null;
    mutate((draft) => {
      const index = draft.transactions.findIndex((tx) => tx.id === id);
      if (index < 0) return;
      const merged = {
        ...draft.transactions[index],
        ...patch,
        tags: patch.tags === undefined ? draft.transactions[index].tags : parseTags(patch.tags),
        updatedAt: nowISO(),
      };
      if (merged.amountMinor != null) merged.amountMinor = Math.round(Math.abs(Number(merged.amountMinor)) || 0);
      draft.transactions[index] = merged;
      updated = merged;
    });
    return updated;
  }

  function deleteTransaction(id) {
    let removed = null;
    mutate((draft) => {
      const index = draft.transactions.findIndex((tx) => tx.id === id);
      if (index >= 0) removed = draft.transactions.splice(index, 1)[0];
    });
    return removed;
  }

  /** Deletes several rows in one change (a whole bad-currency batch). */
  function deleteTransactions(ids) {
    const set = new Set(ids);
    let removed = 0;
    mutate((draft) => {
      const before = draft.transactions.length;
      draft.transactions = draft.transactions.filter((tx) => !set.has(tx.id));
      removed = before - draft.transactions.length;
    });
    return removed;
  }

  /** Re-tags every row in [fromCode] to [toCode] (fixing a bad imported code). */
  function changeCurrency(fromCode, toCode) {
    const to = String(toCode || '').toUpperCase();
    if (!to) return 0;
    let changed = 0;
    mutate((draft) => {
      for (const tx of draft.transactions) {
        if (tx.currency === fromCode) {
          tx.currency = to;
          changed++;
        }
      }
    });
    return changed;
  }

  function duplicateTransaction(id) {
    const source = state.transactions.find((tx) => tx.id === id);
    if (!source) return null;
    return addTransaction({ ...source, id: undefined, dateTime: undefined, source: 'MANUAL' });
  }

  function setTransactionReimbursed(id, reimbursed) {
    return updateTransaction(id, { reimbursed: Boolean(reimbursed), reimbursable: true });
  }

  // --------------------------------------------------------------------- rules

  function addRule(input) {
    const rule = createRule(input);
    mutate((draft) => {
      draft.rules.push(rule);
    });
    return rule;
  }

  function updateRule(id, patch) {
    mutate((draft) => {
      const index = draft.rules.findIndex((rule) => rule.id === id);
      if (index >= 0) draft.rules[index] = createRule({ ...draft.rules[index], ...patch, id });
    });
  }

  function deleteRule(id) {
    mutate((draft) => {
      draft.rules = draft.rules.filter((rule) => rule.id !== id);
    });
  }

  /**
   * Applies the rules to rows already in the ledger.
   * @param {{ onlyUncategorized?: boolean }} options
   * @returns {{ changed: number }}
   */
  function applyRules({ onlyUncategorized = false } = {}) {
    let changed = 0;
    mutate((draft) => {
      const snapshot = { ...draft };
      for (const tx of draft.transactions) {
        if (onlyUncategorized && tx.category && tx.category !== 'Others') continue;
        const outcome = runRules(draft.rules, tx, snapshot);
        if (!outcome.ruleIds.length) continue;
        const next = applyRuleResult(tx, outcome);
        // Existing rows are never deleted by a rule; a block just changes nothing here.
        if (!next) continue;
        if (
          next.category !== tx.category ||
          next.type !== tx.type ||
          next.tags.join('|') !== (tx.tags ?? []).join('|')
        ) {
          tx.category = next.category;
          tx.type = next.type;
          tx.tags = next.tags;
          tx.updatedAt = nowISO();
          changed++;
        }
      }
    });
    return { changed };
  }

  // ---------------------------------------------------------------- categories

  function addCategory({ name, emoji = '📦', color = '#757575', isIncome = false }) {
    const clean = String(name || '').trim();
    if (!clean) throw new Error('Enter a category name.');
    if (state.categories.some((c) => c.name.toLowerCase() === clean.toLowerCase())) {
      throw new Error(`"${clean}" already exists.`);
    }
    const category = { id: uid('cat'), name: clean, emoji, color, isIncome, builtIn: false };
    mutate((draft) => {
      draft.categories.push(category);
    });
    return category;
  }

  function renameCategory(oldName, newName) {
    const clean = String(newName || '').trim();
    if (!clean) throw new Error('Enter a category name.');
    if (oldName === clean) return;
    if (state.categories.some((c) => c.name.toLowerCase() === clean.toLowerCase())) {
      throw new Error(`"${clean}" already exists.`);
    }
    mutate((draft) => {
      const cat = draft.categories.find((c) => c.name === oldName);
      if (cat) cat.name = clean;
      for (const tx of draft.transactions) if (tx.category === oldName) tx.category = clean;
      for (const budget of draft.budgets) {
        budget.categoryNames = budget.categoryNames.map((name) => (name === oldName ? clean : name));
      }
    });
  }

  function deleteCategory(name) {
    const category = state.categories.find((c) => c.name === name);
    if (!category) return;
    if (category.builtIn) throw new Error('Built-in categories can be renamed, but not deleted.');
    mutate((draft) => {
      draft.categories = draft.categories.filter((c) => c.name !== name);
      for (const tx of draft.transactions) if (tx.category === name) tx.category = 'Others';
      for (const budget of draft.budgets) {
        budget.categoryNames = budget.categoryNames.filter((n) => n !== name);
      }
    });
  }

  function updateCategory(name, patch) {
    mutate((draft) => {
      const cat = draft.categories.find((c) => c.name === name);
      if (cat) Object.assign(cat, patch);
    });
  }

  // ------------------------------------------------------------------- budgets

  function addBudget(input) {
    const budget = createBudget(input);
    mutate((draft) => {
      draft.budgets.push(budget);
    });
    return budget;
  }

  function updateBudget(id, patch) {
    mutate((draft) => {
      const index = draft.budgets.findIndex((b) => b.id === id);
      if (index >= 0) draft.budgets[index] = { ...draft.budgets[index], ...patch };
    });
  }

  function deleteBudget(id) {
    mutate((draft) => {
      draft.budgets = draft.budgets.filter((b) => b.id !== id);
    });
  }

  // --------------------------------------------------------------------- goals

  function addGoal(input) {
    const goal = createGoal(input);
    mutate((draft) => {
      draft.goals.push(goal);
    });
    return goal;
  }

  function updateGoal(id, patch) {
    mutate((draft) => {
      const index = draft.goals.findIndex((g) => g.id === id);
      if (index >= 0) draft.goals[index] = { ...draft.goals[index], ...patch };
    });
  }

  function contributeToGoal(id, amountMinor) {
    const amount = Math.round(Number(amountMinor) || 0);
    if (amount === 0) return;
    mutate((draft) => {
      const goal = draft.goals.find((g) => g.id === id);
      if (!goal) return;
      goal.savedMinor = Math.max(0, goal.savedMinor + amount);
    });
  }

  function deleteGoal(id) {
    mutate((draft) => {
      draft.goals = draft.goals.filter((g) => g.id !== id);
    });
  }

  // --------------------------------------------------------------------- bills

  function addBill(input) {
    const bill = createBill(input);
    mutate((draft) => {
      draft.bills.push(bill);
    });
    return bill;
  }

  function updateBill(id, patch) {
    mutate((draft) => {
      const index = draft.bills.findIndex((b) => b.id === id);
      if (index >= 0) draft.bills[index] = { ...draft.bills[index], ...patch };
    });
  }

  function deleteBill(id) {
    mutate((draft) => {
      draft.bills = draft.bills.filter((b) => b.id !== id);
    });
  }

  /** Records a bill payment as an expense and moves its due date forward. */
  function payBill(id, dateTime) {
    const bill = state.bills.find((b) => b.id === id);
    if (!bill) return null;
    const tx = addTransaction({
      amountMinor: bill.amountMinor,
      currency: bill.currency,
      type: 'EXPENSE',
      merchant: bill.name,
      category: bill.category,
      dateTime: dateTime || nowISO(),
      billId: bill.id,
    });
    updateBill(id, { nextDue: nextDueDate(bill.nextDue, bill.cycle) });
    return tx;
  }

  // ------------------------------------------------------------------ accounts

  function addAccount(input) {
    const account = createAccount(input);
    mutate((draft) => {
      draft.accounts.push(account);
    });
    return account;
  }

  function updateAccount(id, patch) {
    mutate((draft) => {
      const index = draft.accounts.findIndex((a) => a.id === id);
      if (index >= 0) draft.accounts[index] = { ...draft.accounts[index], ...patch };
    });
  }

  function deleteAccount(id) {
    mutate((draft) => {
      draft.accounts = draft.accounts.filter((a) => a.id !== id);
      for (const tx of draft.transactions) if (tx.accountId === id) tx.accountId = null;
    });
  }

  // ------------------------------------------------------------------ settings

  function updateSettings(patch) {
    mutate((draft) => {
      draft.settings = { ...draft.settings, ...patch };
    });
  }

  // ---------------------------------------------------------------------- chat

  function addChatMessage(role, text) {
    const message = { id: uid('msg'), role, text, at: nowISO() };
    mutate((draft) => {
      draft.chat.push(message);
      if (draft.chat.length > 100) draft.chat = draft.chat.slice(-100);
    });
    return message;
  }

  function clearChat() {
    mutate((draft) => {
      draft.chat = [];
    });
  }

  // ---------------------------------------------------------------- bulk data

  /**
   * Adds many transactions at once, skipping likely duplicates when asked.
   * @returns {{ added: number, skipped: number }}
   */
  function importTransactions(list, { dedupe = true } = {}) {
    const normalized = normalizeState({ transactions: list }).transactions;
    let added = 0;
    let skipped = 0;
    let blocked = 0;
    mutate((draft) => {
      const matcher = createTransactionMatcher(draft.transactions);
      for (const incoming of normalized) {
        // Smart Rules run before anything is written: a block drops the row,
        // the rest patch it (category, tags).
        const outcome = runRules(draft.rules, incoming, draft);
        const tx = applyRuleResult(incoming, outcome);
        if (!tx) {
          blocked++;
          continue;
        }
        const existing = dedupe ? matcher.match(tx) : null;
        if (existing) {
          skipped++;
          matcher.consume(existing.row);
          // Re-importing the same SMS export backfills the original message on
          // rows saved before it was kept, instead of doing nothing.
          if (tx.smsBody && !existing.row.smsBody) {
            existing.row.smsBody = tx.smsBody;
            existing.row.smsSender = tx.smsSender || existing.row.smsSender || '';
            existing.row.updatedAt = nowISO();
          }
          continue;
        }
        const row = { ...tx, source: tx.source === 'DEMO' ? 'DEMO' : 'IMPORT' };
        draft.transactions.push(row);
        matcher.add(row);
        added++;
      }
      draft.transactions.sort((a, b) => b.dateTime.localeCompare(a.dateTime));
    });
    return blocked ? { added, skipped, blocked } : { added, skipped };
  }

  function exportBackup() {
    return JSON.stringify(
      {
        app: 'PennyWise',
        format: 'pennywise-web-backup',
        version: STATE_VERSION,
        exportedAt: nowISO(),
        state,
      },
      null,
      2,
    );
  }

  /**
   * Restores a backup, in either the web app's own JSON shape or the Android
   * app's `PennyWise Backup v1.x` format (converted by android-backup.js).
   * @returns {{ state: object, counts: Record<string, number>|null }}
   */
  function importBackup(text) {
    if (isEncryptedBackup(text)) {
      throw new Error('That backup is encrypted. Export a plain backup from the phone, or decrypt it first.');
    }
    let parsed;
    try {
      parsed = typeof text === 'string' ? JSON.parse(text) : text;
    } catch {
      throw new Error('That file is not readable JSON.');
    }
    let raw;
    let counts = null;
    if (isAndroidBackup(parsed)) {
      const converted = androidBackupToState(parsed);
      raw = converted.state;
      counts = converted.counts;
    } else if (isIosBackup(parsed)) {
      const converted = iosBackupToState(parsed);
      raw = converted.state;
      counts = converted.counts;
    } else if (parsed && parsed.state) {
      raw = parsed.state;
    } else {
      raw = parsed;
    }
    if (!raw || typeof raw !== 'object') throw new Error('This does not look like a PennyWise backup.');
    const next = normalizeState(raw);
    const sourceTransactions = counts?.sourceTransactions ?? (Array.isArray(raw.transactions) ? raw.transactions.length : 0);
    if (sourceTransactions > 0 && next.transactions.length === 0) {
      throw new Error('The backup has transactions, but none could be read.');
    }
    commit(next);
    return { state: next, counts };
  }

  function loadDemoData() {
    const demo = demoState(options.now ? options.now() : new Date());
    mutate((draft) => {
      const seen = new Set(
        draft.transactions.map((tx) => `${tx.dateTime}|${tx.amountMinor}|${tx.currency}|${tx.merchant}`),
      );
      for (const tx of demo.transactions) {
        const key = `${tx.dateTime}|${tx.amountMinor}|${tx.currency}|${tx.merchant}`;
        if (!seen.has(key)) {
          seen.add(key);
          draft.transactions.push(tx);
        }
      }
      draft.transactions.sort((a, b) => b.dateTime.localeCompare(a.dateTime));
      for (const budget of demo.budgets) {
        if (!draft.budgets.some((b) => b.name === budget.name)) draft.budgets.push(budget);
      }
      for (const goal of demo.goals) {
        if (!draft.goals.some((g) => g.name === goal.name)) draft.goals.push(goal);
      }
      for (const bill of demo.bills) {
        if (!draft.bills.some((b) => b.name === bill.name)) draft.bills.push(bill);
      }
      for (const account of demo.accounts) {
        if (!draft.accounts.some((a) => a.id === account.id)) draft.accounts.push(account);
      }
      if (draft.chat.length === 0) draft.chat = demo.chat;
      draft.meta.demoSeeded = true;
    });
  }

  function clearAll() {
    commit(defaultState());
  }

  function resetSettings() {
    mutate((draft) => {
      draft.settings = defaultSettings();
    });
  }

  return {
    getState,
    subscribe,
    // transactions
    addTransaction,
    updateTransaction,
    deleteTransaction,
    deleteTransactions,
    changeCurrency,
    duplicateTransaction,
    setTransactionReimbursed,
    // categories
    addCategory,
    renameCategory,
    deleteCategory,
    updateCategory,
    // budgets
    addBudget,
    updateBudget,
    deleteBudget,
    // goals
    addGoal,
    updateGoal,
    contributeToGoal,
    deleteGoal,
    // bills
    addBill,
    updateBill,
    deleteBill,
    payBill,
    // accounts
    addAccount,
    updateAccount,
    deleteAccount,
    // rules
    addRule,
    updateRule,
    deleteRule,
    applyRules,
    // settings & chat
    updateSettings,
    addChatMessage,
    clearChat,
    // bulk
    importTransactions,
    exportBackup,
    importBackup,
    loadDemoData,
    clearAll,
    resetSettings,
  };
}

/** Advances a bill's due date one cycle, clamping to the end of short months. */
export function nextDueDate(due, cycle) {
  const [y, m, d] = String(due).split('-').map(Number);
  const date = new Date(y || 2000, (m || 1) - 1, d || 1);
  if (cycle === 'WEEKLY') {
    date.setDate(date.getDate() + 7);
  } else {
    const months = cycle === 'YEARLY' ? 12 : cycle === 'QUARTERLY' ? 3 : 1;
    const day = date.getDate();
    const target = new Date(date.getFullYear(), date.getMonth() + months, 1);
    const lastDay = new Date(target.getFullYear(), target.getMonth() + 1, 0).getDate();
    target.setDate(Math.min(day, lastDay));
    date.setTime(target.getTime());
  }
  const pad = (n) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}
