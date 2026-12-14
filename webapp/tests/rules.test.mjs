import test from 'node:test';
import assert from 'node:assert/strict';

import { createStore } from '../js/store.js';
import { memoryAdapter } from '../js/storage.js';
import { createRule, normalizeState } from '../js/models.js';
import { applyRuleResult, conditionMatches, describeConditions, ruleFromPhone, runRules, ruleMatches } from '../js/rules.js';

const state = { accounts: [{ id: 'a1', bankName: 'HDFC Bank', last4: '4821' }] };

const tx = (overrides = {}) => ({
  id: 't1',
  amountMinor: 45000,
  currency: 'INR',
  type: 'EXPENSE',
  merchant: 'Swiggy',
  category: 'Others',
  note: 'team lunch',
  smsBody: 'Rs 450 debited at Swiggy',
  accountId: 'a1',
  tags: [],
  dateTime: '2026-11-12T13:30',
  ...overrides,
});

test('conditions read the transaction fields', () => {
  assert.equal(conditionMatches({ field: 'MERCHANT', op: 'CONTAINS', value: 'swig' }, tx(), state), true);
  assert.equal(conditionMatches({ field: 'MERCHANT', op: 'STARTS_WITH', value: 'Swig' }, tx(), state), true);
  assert.equal(conditionMatches({ field: 'CATEGORY', op: 'EQUALS', value: 'Others' }, tx(), state), true);
  assert.equal(conditionMatches({ field: 'NARRATION', op: 'CONTAINS', value: 'lunch' }, tx(), state), true);
  assert.equal(conditionMatches({ field: 'SMS_TEXT', op: 'CONTAINS', value: 'debited' }, tx(), state), true);
  assert.equal(conditionMatches({ field: 'BANK_NAME', op: 'EQUALS', value: 'hdfc bank' }, tx(), state), true);
  assert.equal(conditionMatches({ field: 'ACCOUNT', op: 'EQUALS', value: 'HDFC Bank||4821' }, tx(), state), true);
  assert.equal(conditionMatches({ field: 'ACCOUNT', op: 'NOT_EQUALS', value: 'HDFC Bank||4821' }, tx(), state), false);
  assert.equal(conditionMatches({ field: 'TYPE', op: 'EQUALS', value: 'EXPENSE' }, tx(), state), true);
  assert.equal(conditionMatches({ field: 'AMOUNT', op: 'GREATER_THAN', value: '400' }, tx(), state), true);
  assert.equal(conditionMatches({ field: 'AMOUNT', op: 'LESS_THAN', value: '400' }, tx(), state), false);
  assert.equal(conditionMatches({ field: 'AMOUNT', op: 'EQUALS', value: '450' }, tx(), state), true);
});

test('a rule needs conditions and honours each condition join', () => {
  const base = createRule({
    name: 'r',
    conditions: [
      { field: 'MERCHANT', op: 'CONTAINS', value: 'Swiggy' },
      { field: 'AMOUNT', op: 'GREATER_THAN', value: '1000' },
    ],
  });
  assert.equal(ruleMatches(base, tx(), state), false, 'AND: one fails');
  const anyMatch = {
    ...base,
    conditions: base.conditions.map((condition, index) => ({ ...condition, join: index ? 'OR' : 'AND' })),
  };
  assert.equal(ruleMatches(anyMatch, tx(), state), true, 'OR: one holds');
  assert.equal(ruleMatches(createRule({ name: 'empty' }), tx(), state), false, 'no conditions never fires');
});

test('conditions fold left to right, as on the phone', () => {
  // (false AND true) OR true = true; a plain AND/OR split would differ.
  const rule = createRule({
    name: 'mixed',
    conditions: [
      { field: 'MERCHANT', op: 'CONTAINS', value: 'Never' },
      { field: 'MERCHANT', op: 'CONTAINS', value: 'Swiggy', join: 'AND' },
      { field: 'TYPE', op: 'EQUALS', value: 'EXPENSE', join: 'OR' },
    ],
  });
  assert.equal(ruleMatches(rule, tx(), state), true);
});

test('calendar conditions compare the transaction date and clock', () => {
  const at = (field, op, value) => conditionMatches({ field, op, value }, tx(), state);
  assert.equal(at('TRANSACTION_DATE', 'EQUALS', '2026-11-12'), true);
  assert.equal(at('TRANSACTION_DATE', 'LESS_THAN', '2026-11-13'), true);
  assert.equal(at('TRANSACTION_DATE', 'GREATER_THAN', '2026-11-12'), false);
  assert.equal(at('TRANSACTION_TIME', 'GREATER_THAN', '13:00'), true);
  assert.equal(at('TRANSACTION_TIME', 'LESS_THAN_OR_EQUAL', '13:30'), true);
  assert.equal(at('TRANSACTION_HOUR', 'EQUALS', '13'), true);
  assert.equal(at('TRANSACTION_DAY_OF_WEEK', 'EQUALS', '4'), true, '2026-11-12 is a Thursday');
  assert.equal(at('TRANSACTION_DAY_OF_WEEK', 'IN', '1,4,7'), true);
  assert.equal(at('TRANSACTION_DAY_OF_MONTH', 'EQUALS', '12'), true);
  assert.equal(at('TRANSACTION_DAY_OF_MONTH', 'IN', '1,12'), true);
  // Invalid values make the condition a non-match, never a crash.
  assert.equal(at('TRANSACTION_DATE', 'EQUALS', '12-11-2026'), false);
  assert.equal(at('TRANSACTION_HOUR', 'EQUALS', '99'), false);
});

test('runRules collects the actions of every matching rule', () => {
  const rules = [
    createRule({ name: 'a', conditions: [{ field: 'MERCHANT', op: 'CONTAINS', value: 'Swiggy' }], actions: { setCategory: 'Food & Dining' } }),
    createRule({ name: 'b', conditions: [{ field: 'TYPE', op: 'EQUALS', value: 'EXPENSE' }], actions: { addTags: ['eating out'] } }),
    createRule({ name: 'c', conditions: [{ field: 'MERCHANT', op: 'CONTAINS', value: 'Swiggy' }], actions: { block: true } }),
  ];
  const outcome = runRules(rules, tx(), state);
  assert.equal(outcome.blocked, true);
  assert.deepEqual(outcome.actions, [
    { type: 'SET', field: 'CATEGORY', value: 'Food & Dining' },
    { type: 'ADD_TAG', field: 'TAGS', value: 'eating out' },
  ]);
  assert.equal(outcome.ruleIds.length, 3);

  const applied = applyRuleResult(tx(), runRules([rules[0], rules[1]], tx(), state));
  assert.equal(applied.category, 'Food & Dining');
  assert.deepEqual(applied.tags, ['eating out']);
  assert.equal(applyRuleResult(tx(), outcome), null, 'blocked rows are dropped');
});

test('a disabled rule does not run', () => {
  const rule = createRule({ name: 'off', enabled: false, conditions: [{ field: 'TYPE', op: 'EQUALS', value: 'EXPENSE' }], actions: { block: true } });
  assert.equal(runRules([rule], tx(), state).blocked, false);
});

test('a rule with no actions leaves the transaction as it is', () => {
  const rule = createRule({ name: 'noop', conditions: [{ field: 'TYPE', op: 'EQUALS', value: 'EXPENSE' }] });
  assert.deepEqual(applyRuleResult(tx(), runRules([rule], tx(), state)), tx());
});

test('describeConditions reads like the rule editor', () => {
  const rule = createRule({
    name: 'r',
    conditions: [
      { field: 'MERCHANT', op: 'CONTAINS', value: 'Swiggy' },
      { field: 'AMOUNT', op: 'GREATER_THAN', value: '100' },
    ],
  });
  assert.equal(describeConditions(rule), 'Merchant contains "Swiggy" and Amount greater than "100"');
  const anyMatch = createRule({
    name: 'r',
    match: 'OR',
    conditions: [
      { field: 'MERCHANT', op: 'CONTAINS', value: 'Swiggy' },
      { field: 'AMOUNT', op: 'GREATER_THAN', value: '100' },
    ],
  });
  assert.equal(describeConditions(anyMatch), 'Merchant contains "Swiggy" or Amount greater than "100"');
});

test('importing runs the rules and blocked rows are left out', () => {
  const store = createStore(memoryAdapter());
  store.addRule({
    name: 'Food',
    conditions: [{ field: 'MERCHANT', op: 'CONTAINS', value: 'Swiggy' }],
    actions: { setCategory: 'Food & Dining', addTags: ['eating out'] },
  });
  store.addRule({
    name: 'No OTP spam',
    conditions: [{ field: 'MERCHANT', op: 'CONTAINS', value: 'Junk' }],
    actions: { block: true },
  });
  const result = store.importTransactions([
    { amountMinor: 45000, currency: 'INR', type: 'EXPENSE', merchant: 'Swiggy', category: 'Others', dateTime: '2026-11-12T13:30' },
    { amountMinor: 100, currency: 'INR', type: 'EXPENSE', merchant: 'Junk sender', category: 'Others', dateTime: '2026-11-12T14:00' },
  ]);
  assert.deepEqual(result, { added: 1, skipped: 0, blocked: 1 });
  const [row] = store.getState().transactions;
  assert.equal(row.merchant, 'Swiggy');
  assert.equal(row.category, 'Food & Dining');
  assert.deepEqual(row.tags, ['eating out']);
});

test('applyRules updates existing rows, and only uncategorized when asked', () => {
  const store = createStore(memoryAdapter());
  const food = store.addTransaction({ amount: 450, currency: 'INR', type: 'EXPENSE', merchant: 'Swiggy', category: 'Food & Dining', dateTime: '2026-11-12T13:30' });
  const other = store.addTransaction({ amount: 200, currency: 'INR', type: 'EXPENSE', merchant: 'Swiggy', category: 'Others', dateTime: '2026-11-13T13:30' });
  store.addRule({
    name: 'Tag Swiggy',
    conditions: [{ field: 'MERCHANT', op: 'CONTAINS', value: 'Swiggy' }],
    actions: { addTags: ['food'] },
  });
  assert.equal(store.applyRules().changed, 2);
  assert.deepEqual(store.getState().transactions.find((t) => t.id === food.id).tags, ['food']);
  assert.deepEqual(store.getState().transactions.find((t) => t.id === other.id).tags, ['food']);
  // Tags are already there: a second run changes nothing.
  assert.equal(store.applyRules().changed, 0);
  // Uncategorized scope skips rows with a real category.
  store.addRule({
    name: 'Fill category',
    conditions: [{ field: 'MERCHANT', op: 'CONTAINS', value: 'Swiggy' }],
    actions: { setCategory: 'Food & Dining' },
  });
  store.applyRules({ onlyUncategorized: true });
  assert.equal(store.getState().transactions.find((t) => t.id === other.id).category, 'Food & Dining');
});

test('rules round-trip through a backup', () => {
  const store = createStore(memoryAdapter());
  store.addRule({ name: 'Keep me', conditions: [{ field: 'TYPE', op: 'EQUALS', value: 'INCOME' }], actions: { block: true } });
  const copy = createStore(memoryAdapter());
  copy.importBackup(store.exportBackup());
  assert.equal(copy.getState().rules.length, 1);
  assert.equal(copy.getState().rules[0].name, 'Keep me');
  assert.deepEqual(copy.getState().rules[0].actions, [{ type: 'BLOCK', field: 'CATEGORY', value: '' }]);
});

test('a phone rule converts when everything it does is supported', () => {
  const rule = ruleFromPhone({
    name: 'Large HDFC spends are food',
    conditions: JSON.stringify([
      { field: 'ACCOUNT', operator: 'EQUALS', value: 'HDFC Bank||1234', logicalOperator: 'AND' },
      { field: 'AMOUNT', operator: 'GREATER_THAN', value: '500', logicalOperator: 'AND' },
    ]),
    actions: JSON.stringify([
      { field: 'CATEGORY', actionType: 'SET', value: 'Food & Dining' },
      { field: 'TAGS', actionType: 'ADD_TAG', value: 'big' },
    ]),
  });
  assert.equal(rule.name, 'Large HDFC spends are food');
  assert.equal(rule.match, 'AND');
  assert.equal(rule.conditions.length, 2);
  assert.deepEqual(rule.actions, [
    { type: 'SET', field: 'CATEGORY', value: 'Food & Dining' },
    { type: 'ADD_TAG', field: 'TAGS', value: 'big' },
  ]);
});

test('a phone rule converts every condition the mobile evaluator knows', () => {
  const rule = ruleFromPhone({
    conditions: [
      { field: 'TRANSACTION_TIME', operator: 'LESS_THAN', value: '09:00', logicalOperator: 'AND' },
      { field: 'TRANSACTION_DAY_OF_WEEK', operator: 'IN', value: '1,6,7', logicalOperator: 'OR' },
      { field: 'TRANSACTION_DATE', operator: 'GREATER_THAN', value: '2026-01-01', logicalOperator: 'AND' },
    ],
    actions: [
      { field: 'CATEGORY', actionType: 'SET', value: 'X' },
      { field: 'TYPE', actionType: 'SET', value: 'INCOME' },
    ],
  });
  assert.ok(rule, 'no longer skipped');
  assert.deepEqual(
    rule.conditions.map((condition) => condition.join),
    ['AND', 'OR', 'AND'],
    'mixed AND / OR is kept per condition',
  );
  assert.deepEqual(rule.actions, [
    { type: 'SET', field: 'CATEGORY', value: 'X' },
    { type: 'SET', field: 'TYPE', value: 'INCOME' },
  ]);
});

test('a phone rule the web engine cannot represent is skipped, not narrowed', () => {
  const supported = (overrides = {}) =>
    ruleFromPhone({
      conditions: [{ field: 'MERCHANT', operator: 'CONTAINS', value: 'x' }],
      actions: [{ field: 'CATEGORY', actionType: 'SET', value: 'X' }],
      ...overrides,
    });
  // A field it lacks.
  assert.equal(supported({ conditions: [{ field: 'FOO', operator: 'EQUALS', value: 'x' }] }), null);
  // An operator it lacks for that field.
  assert.equal(supported({ conditions: [{ field: 'MERCHANT', operator: 'GREATER_THAN', value: '5' }] }), null);
  // An action it lacks (an unknown field).
  assert.equal(supported({ actions: [{ field: 'FOO', actionType: 'SET', value: 'x' }] }), null);
  // Broken JSON.
  assert.equal(ruleFromPhone({ conditions: 'not json', actions: '[]' }), null);
});

test('a transfer-leg account action files the row under that account', () => {
  const rule = ruleFromPhone({
    name: 'File transfers',
    conditions: [{ field: 'TYPE', operator: 'EQUALS', value: 'TRANSFER' }],
    actions: [{ field: 'TRANSFER_FROM_ACCOUNT', actionType: 'SET', value: 'HDFC Bank||4821' }],
  });
  assert.ok(rule, 'no longer skipped');
  assert.deepEqual(rule.actions, [{ type: 'SET', field: 'ACCOUNT', value: 'HDFC Bank||4821' }]);

  const transfer = tx({ type: 'TRANSFER', accountId: null });
  const outcome = runRules([rule], transfer, state);
  assert.deepEqual(outcome.actions, [{ type: 'SET', field: 'ACCOUNT_ID', value: 'a1' }]);
  assert.equal(applyRuleResult(transfer, outcome).accountId, 'a1');

  // An account this device doesn't have leaves the row where it is.
  const unknown = ruleFromPhone({
    conditions: [{ field: 'TYPE', operator: 'EQUALS', value: 'TRANSFER' }],
    actions: [{ field: 'TRANSFER_TO_ACCOUNT', actionType: 'SET', value: 'Nope Bank||0000' }],
  });
  assert.deepEqual(runRules([unknown], transfer, state).actions, []);
});

test('phone rules come in with an Android backup', () => {
  const backup = {
    _format: 'PennyWise Backup v1.3',
    database: {
      rules: [
        {
          name: 'Tag rent',
          conditions: JSON.stringify([{ field: 'CATEGORY', operator: 'EQUALS', value: 'Rent' }]),
          actions: JSON.stringify([{ field: 'TAGS', actionType: 'ADD_TAG', value: 'fixed' }]),
          isActive: true,
        },
        {
          name: 'Too fancy',
          conditions: JSON.stringify([{ field: 'TRANSACTION_HOUR', operator: 'EQUALS', value: '9' }]),
          actions: JSON.stringify([{ field: 'FOO', actionType: 'SET', value: 'x' }]),
          isActive: true,
        },
      ],
    },
  };
  const store = createStore(memoryAdapter());
  const result = store.importBackup(JSON.stringify(backup));
  assert.equal(result.counts.rules, 1);
  assert.equal(result.counts.rulesSkipped, 1);
  assert.equal(store.getState().rules[0].name, 'Tag rent');
  assert.deepEqual(store.getState().rules[0].actions, [{ type: 'ADD_TAG', field: 'TAGS', value: 'fixed' }]);
  // The skipped rule is reported by name and reason, so it can be reviewed.
  assert.equal(result.skippedRules.length, 1);
  assert.equal(result.skippedRules[0].name, 'Too fancy');
  assert.match(result.skippedRules[0].reason, /FOO/);
});

test('phone rules come in with an iPhone backup', () => {
  const backup = {
    version: 22,
    exportDate: '2026-11-20T10:00:00Z',
    transactions: [],
    categories: [],
    budgets: [],
    accounts: [],
    extras: {
      rules: [
        {
          id: 'r1',
          name: 'Block OTP',
          priority: 1,
          conditionsJson: JSON.stringify([{ field: 'SMS_TEXT', operator: 'CONTAINS', value: 'OTP' }]),
          actionsJson: JSON.stringify([{ field: 'CATEGORY', actionType: 'BLOCK', value: '' }]),
          isActive: true,
          isSystemTemplate: false,
          createdAtEpochMillis: 1762348800000,
        },
      ],
    },
  };
  const store = createStore(memoryAdapter());
  const result = store.importBackup(JSON.stringify(backup));
  assert.equal(result.counts.rules, 1);
  assert.deepEqual(store.getState().rules[0].actions, [{ type: 'BLOCK', field: 'CATEGORY', value: '' }]);
});

test('normalizeState repairs malformed rules', () => {
  const normalized = normalizeState({
    rules: [
      { name: 'ok', conditions: [{ field: 'TYPE', op: 'EQUALS', value: 'EXPENSE' }, null], actions: { addTags: 'a, b' } },
      null,
      { notAName: true },
    ],
  });
  assert.equal(normalized.rules.length, 1);
  assert.equal(normalized.rules[0].conditions.length, 1);
  assert.deepEqual(normalized.rules[0].actions, [
    { type: 'ADD_TAG', field: 'TAGS', value: 'a' },
    { type: 'ADD_TAG', field: 'TAGS', value: 'b' },
  ]);
});
