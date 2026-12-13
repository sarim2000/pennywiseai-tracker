/**
 * Demo ledger for a fresh install ("Load demo data"), in the spirit of
 * scripts/seed-debug.sh on Android: realistic months of transactions so Home,
 * Analytics and Chat have something to show. Deterministic per day, so the
 * same month always seeds the same rows.
 */

import { addDays, addMonths, startOfMonth, toISODateTime } from './dates.js';
import { toMinor } from './money.js';
import { createBill, createBudget, createGoal, uid } from './models.js';

function mulberry32(seed) {
  let a = seed >>> 0;
  return function random() {
    a |= 0;
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const MERCHANTS = [
  ['Swiggy', 'Food & Dining', [180, 720]],
  ['Zomato', 'Food & Dining', [190, 680]],
  ['Starbucks', 'Food & Dining', [280, 480]],
  ['BigBasket', 'Groceries', [700, 2600]],
  ['DMart', 'Groceries', [500, 2200]],
  ['Uber', 'Transportation', [120, 480]],
  ['Ola', 'Transportation', [90, 360]],
  ['Amazon', 'Shopping', [300, 3800]],
  ['Flipkart', 'Shopping', [400, 2900]],
  ['Apollo Pharmacy', 'Healthcare', [150, 850]],
  ['BookMyShow', 'Entertainment', [250, 700]],
  ['IndiGo', 'Travel', [2800, 7200]],
  ['Nykaa', 'Personal Care', [300, 1200]],
  ['Cult.fit', 'Fitness', [999, 2499]],
  ['Cafe Coffee Day', 'Food & Dining', [120, 320]],
  ['Decathlon', 'Fitness', [600, 2400]],
];

/**
 * @returns {{
 *   transactions: object[], budgets: object[], goals: object[], bills: object[],
 *   accounts: object[], chat: object[]
 * }}
 */
export function demoState(now = new Date()) {
  const transactions = [];
  const push = (date, merchant, category, amountMajor, type, currency, accountId, note = '') => {
    transactions.push({
      id: uid('tx'),
      amountMinor: toMinor(amountMajor, currency),
      currency,
      type,
      merchant,
      category,
      dateTime: toISODateTime(date),
      accountId,
      note,
      tags: [],
      source: 'DEMO',
      createdAt: toISODateTime(date),
      updatedAt: toISODateTime(date),
    });
  };

  const accounts = [
    {
      id: 'acct_hdfc',
      bankName: 'HDFC Bank',
      last4: '4821',
      currency: 'INR',
      balanceMinor: toMinor(142350, 'INR'),
      color: '#1565C0',
      createdAt: toISODateTime(now),
    },
    {
      id: 'acct_icici',
      bankName: 'ICICI Bank',
      last4: '9033',
      currency: 'INR',
      balanceMinor: toMinor(58210, 'INR'),
      color: '#F57C00',
      createdAt: toISODateTime(now),
    },
    {
      id: 'acct_chase',
      bankName: 'Chase',
      last4: '1122',
      currency: 'USD',
      balanceMinor: toMinor(1240, 'USD'),
      color: '#37474F',
      createdAt: toISODateTime(now),
    },
  ];

  for (let monthOffset = 2; monthOffset >= 0; monthOffset--) {
    const monthStart = startOfMonth(addMonths(now, -monthOffset));
    const random = mulberry32(monthStart.getFullYear() * 100 + monthStart.getMonth() + 1);
    const days = monthOffset === 0 ? now.getDate() : new Date(monthStart.getFullYear(), monthStart.getMonth() + 1, 0).getDate();

    // Salary + rent on the 1st.
    push(new Date(monthStart.getFullYear(), monthStart.getMonth(), 1, 9, 15), 'Acme Corp', 'Salary', 85000, 'INCOME', 'INR', 'acct_hdfc');
    push(new Date(monthStart.getFullYear(), monthStart.getMonth(), 1, 10, 0), 'Landlord', 'Rent', 18000, 'EXPENSE', 'INR', 'acct_hdfc');
    // Monthly subscriptions.
    push(new Date(monthStart.getFullYear(), monthStart.getMonth(), 3, 20, 30), 'Netflix', 'Subscriptions', 649, 'EXPENSE', 'INR', 'acct_icici');
    push(new Date(monthStart.getFullYear(), monthStart.getMonth(), 5, 8, 0), 'Airtel', 'Mobile', 599, 'EXPENSE', 'INR', 'acct_hdfc');
    push(new Date(monthStart.getFullYear(), monthStart.getMonth(), 7, 18, 45), 'Spotify', 'Subscriptions', 119, 'EXPENSE', 'INR', 'acct_icici');

    for (let day = 1; day <= days; day++) {
      const date = new Date(monthStart.getFullYear(), monthStart.getMonth(), day, 10 + Math.floor(random() * 10), Math.floor(random() * 60));
      const count = random() < 0.35 ? 0 : random() < 0.75 ? 1 : 2;
      for (let i = 0; i < count; i++) {
        const [merchant, category, [min, max]] = MERCHANTS[Math.floor(random() * MERCHANTS.length)];
        const amount = Math.round(min + random() * (max - min));
        const account = category === 'Shopping' || category === 'Subscriptions' ? 'acct_icici' : 'acct_hdfc';
        push(date, merchant, category, amount, 'EXPENSE', 'INR', account);
      }
      // Occasional investment.
      if (day === 12) {
        push(new Date(monthStart.getFullYear(), monthStart.getMonth(), day, 11, 0), 'Zerodha', 'Investments', 5000, 'INVESTMENT', 'INR', 'acct_hdfc');
      }
    }
  }

  // A few dollar rows, so multi-currency totals show their per-currency lines.
  push(addDays(now, -3), 'Apple Store', 'Shopping', 99, 'EXPENSE', 'USD', 'acct_chase');
  push(addDays(now, -2), 'Blue Bottle Coffee', 'Food & Dining', 6.5, 'EXPENSE', 'USD', 'acct_chase');
  push(addDays(now, -1), 'Whole Foods', 'Groceries', 54.2, 'EXPENSE', 'USD', 'acct_chase');

  transactions.sort((a, b) => b.dateTime.localeCompare(a.dateTime));

  const budgets = [
    createBudget({ name: 'Food & Dining', categoryNames: ['Food & Dining'], limit: 8000, currency: 'INR' }),
    createBudget({ name: 'Groceries', categoryNames: ['Groceries'], limit: 6000, currency: 'INR' }),
    createBudget({ name: 'Shopping', categoryNames: ['Shopping', 'Personal Care'], limit: 5000, currency: 'INR' }),
    createBudget({ name: 'Getting around', categoryNames: ['Transportation'], limit: 3000, currency: 'INR' }),
  ];

  const goals = [
    createGoal({ name: 'Emergency fund', emoji: '🛟', target: 200000, savedMinor: toMinor(75000, 'INR'), currency: 'INR', deadline: toISODateTime(addMonths(now, 8)).slice(0, 10) }),
    createGoal({ name: 'Japan trip', emoji: '🗾', target: 250000, savedMinor: toMinor(48000, 'INR'), currency: 'INR', deadline: toISODateTime(addMonths(now, 14)).slice(0, 10) }),
    createGoal({ name: 'New laptop', emoji: '💻', target: 140000, savedMinor: toMinor(32000, 'INR'), currency: 'INR' }),
  ];

  const bills = [
    createBill({ name: 'Netflix', emoji: '🎬', amount: 649, currency: 'INR', cycle: 'MONTHLY', nextDue: toISODateTime(addDays(now, 4)).slice(0, 10), category: 'Subscriptions' }),
    createBill({ name: 'Rent', emoji: '🏠', amount: 18000, currency: 'INR', cycle: 'MONTHLY', nextDue: toISODateTime(addDays(now, 12)).slice(0, 10), category: 'Rent' }),
    createBill({ name: 'Airtel', emoji: '📱', amount: 599, currency: 'INR', cycle: 'MONTHLY', nextDue: toISODateTime(addDays(now, 18)).slice(0, 10), category: 'Mobile' }),
  ];

  return {
    transactions,
    budgets,
    goals,
    bills,
    accounts,
    chat: [
      {
        id: uid('msg'),
        role: 'assistant',
        text: "Hi! I'm your PennyWise assistant. Ask me about your spending, budgets or goals - everything stays in this browser.\n\nTry: \"How much did I spend this month?\"",
        at: toISODateTime(now),
      },
    ],
  };
}
