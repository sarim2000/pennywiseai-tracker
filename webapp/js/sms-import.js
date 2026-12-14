/**
 * Bank SMS reading for the web port.
 *
 * The Android app has a per-bank parser for every supported bank in
 * parser-core; the browser gets a generic reader instead. It extracts the
 * amount, direction (debit/credit), merchant, date and account tail from the
 * common message shapes, and skips anything it isn't confident about (OTP and
 * promo messages, messages without an amount) rather than inventing a
 * transaction.
 *
 * Input is an SMS export from the phone:
 *  - Android: "SMS Backup & Restore" XML (`<sms address="..." date="..." body="..."/>`)
 *  - or any plain text file / pasted lines, one message per line,
 *    optionally "SENDER: message".
 */

import { toISODateTime } from './dates.js';
import { parseAmount, toMinor } from './money.js';
import { parseFlexibleDate } from './parse-date.js';

const XML_NAMED = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" };

export function decodeXmlEntities(value) {
  return String(value ?? '').replace(/&(#x?[0-9a-f]+|[a-z]+);/gi, (whole, entity) => {
    if (entity[0] === '#') {
      const code = entity[1].toLowerCase() === 'x' ? parseInt(entity.slice(2), 16) : parseInt(entity.slice(1), 10);
      return Number.isFinite(code) ? String.fromCodePoint(code) : whole;
    }
    return XML_NAMED[entity.toLowerCase()] ?? whole;
  });
}

/** Reads SMS Backup & Restore XML exports into { sender, body, timestamp }. */
export function parseSmsXml(text) {
  const messages = [];
  const tag = /<sms\b([^>]*?)\/?>/gi;
  let match;
  while ((match = tag.exec(String(text)))) {
    const attrs = {};
    for (const attr of match[1].matchAll(/([\w:-]+)\s*=\s*"([^"]*)"/g)) attrs[attr[1].toLowerCase()] = attr[2];
    const body = decodeXmlEntities(attrs.body ?? '').trim();
    if (!body) continue;
    messages.push({
      sender: decodeXmlEntities(attrs.address ?? ''),
      body,
      timestamp: attrs.date ? Number(attrs.date) : null,
    });
  }
  return messages;
}

/** Reads plain text: one message per line, optionally "SENDER: message". */
export function parseSmsText(text) {
  return String(text ?? '')
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean)
    .map((line) => {
      const match = line.match(/^([A-Z][A-Z0-9-]{3,11})\s*:\s*(.+)$/);
      return match
        ? { sender: match[1], body: match[2].trim(), timestamp: null }
        : { sender: '', body: line, timestamp: null };
    });
}

/** XML when it looks like XML, plain text otherwise. */
export function parseSmsMessages(text) {
  return /<sms\b/i.test(String(text)) ? parseSmsXml(text) : parseSmsText(text);
}

// ------------------------------------------------------------------ reader

const SKIP = /\botp\b|one[- ]time password|verification code|do not share|is your otp|valid for \d+ min/i;

// Marketing/offer language. A real transaction SMS can carry a promo line too,
// so this only skips a message when no strong transaction verb backs it up.
const PROMO =
  /\b(offer ends|offer valid|click to avail|to avail|click here|t&c apply|terms (?:and|&) conditions|apply now|pre[- ]approved|instant loan|limited period|hurry|book now|avail now|upgrade now)\b/i;
const STRONG_TXN =
  /\b(debited|credited|spent|withdrawn|deposited|received|paid|purchase of|txn of|transaction of)\b/i;

// "Payment of INR 5,000 has been received towards your Axis Bank Credit Card
// 1234": money moved from the user's own account to their card, not income.
// The account debit is the real transaction, so the confirmation is skipped
// (as the HDFC and Canara parsers do).
const CREDIT_CARD_PAYMENT =
  /\bpayment\b[^\n]{0,80}\b(?:received|credited)\b[^\n]{0,40}\b(?:towards|for|on)\b[^\n]{0,40}\bcredit\s*card\b/i;

// Mandate / auto-pay notices ("NACH Mandate … UMRN … received today for
// processing") announce a standing instruction; no money moved in the message.
const MANDATE_NOTICE = /\b(?:umrn|nach\s+mandate|auto\s*pay)\b/i;
const MANDATE_EVENT =
  /\b(?:for processing|being processed|will be processed|received today|registered|is registered|created|cancell?ed|revoked)\b/i;

const DEBIT = /\b(debit(?:ed)?|spent|used|charged|withdrawn?|withdrawal|paid|purchase|deducted|sent|transferred|dr)\b/i;
// No "cashback"/"salary" here: promo messages ("Get Rs 100 cashback") would
// read as money in. A real one says "credited" or "received".
const CREDIT = /\b(credit(?:ed)?|received|deposit(?:ed)?|refund(?:ed)?|cr)\b/i;

const AMOUNT_RES = [
  /(?:₹|rs\.?|inr|aed|usd|eur|gbp|sar|thb|ngn|npr|bdt|lkr|pkr|kes|qar)\s*([\d,]+(?:\.\d{1,2})?)/i,
  /([\d,]+(?:\.\d{1,2})?)\s*(?:₹|rs\.?|inr|aed|usd|eur|gbp)/i,
  /\$\s*([\d,]+(?:\.\d{1,2})?)/,
  /(?:debited|credited|spent|paid|withdrawn|received|amount of|amt)\s*(?:by|with|for|:)?\s*([\d,]+(?:\.\d{1,2})?)/i,
];

const CURRENCY_HINTS = [
  [/₹|\brs\.?\b|\binr\b/i, 'INR'],
  [/\busd\b|\$/i, 'USD'],
  [/€|\beur\b/i, 'EUR'],
  [/£|\bgbp\b/i, 'GBP'],
  [/د\.إ|\baed\b/i, 'AED'],
  [/﷼|\bsar\b/i, 'SAR'],
  [/₨|\bnpr\b/i, 'NPR'],
  [/฿|\bthb\b/i, 'THB'],
  [/₦|\bngn\b/i, 'NGN'],
  [/৳|\bbdt\b/i, 'BDT'],
  [/₺|\btry\b/i, 'TRY'],
  [/₽|\brub\b/i, 'RUB'],
];

// A balance the bank states in the message ("Avl Bal INR 12,28,554.72").
// The "bal" word is required, so the transaction amount is never picked up.
const STATED_BALANCE_RES = [
  /(?:avl\.?\s*bal(?:ance)?|available\s+bal(?:ance)?|closing\s+bal(?:ance)?|bal(?:ance)?)\s*(?:is|:|-|–)?\s*(?:inr|rs\.?|₹|usd|\$|aed|eur|gbp|sar|thb|ngn|npr|bdt|lkr|pkr)?\s*([\d,]+(?:\.\d{1,2})?)/i,
];

const DATE_TOKEN =
  /\b(\d{4}-\d{1,2}-\d{1,2}|\d{1,2}[./-]\d{1,2}[./-]\d{2,4}|\d{1,2}\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\s+\d{2,4}|(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\s+\d{1,2},?\s+\d{2,4})\b/i;

const ACCOUNT_RES = [
  // 4+ digits: a full account number keeps its last four.
  /(?:a\/c|acct|account|card|ending(?:\s+with)?|no\.?)[^\d]{0,14}(\d{4,})\b/i,
  /\b[x*]{2,}(\d{4})\b/,
];

// The payee stays on its own line: crossing a line break used to swallow the
// message's footer into the merchant. "on" only ends the payee when a date
// follows, so a name like "M/S ON THE GO CAFE" is kept whole.
const PAYEE_END = String.raw`(?=\s+(?:on\s+\d|dt\b|dated\b|via\b|using\b|ref\b|txn\b|upi\b|for\b|with\b)|[.,;\n]|$)`;
const MERCHANT_RES = [
  // The payer follows the linked mobile number: "by a/c linked to mobile
  // XXXXXXXXXX-NAME (IMPS Ref no ...)". Before the "to ..." pattern, which
  // would otherwise read "mobile ...-NAME (IMPS".
  /\blinked\s+to\s+mobile\s+[x*\d]+[-–]\s*([^(\n.]+)/i,
  new RegExp(String.raw`\bat\s+([^,.;\n]+?)${PAYEE_END}`, 'i'),
  new RegExp(String.raw`\btowards\s+([^,.;\n]+?)${PAYEE_END}`, 'i'),
  new RegExp(String.raw`\bto\s+([^,.;\n]+?)${PAYEE_END}`, 'i'),
  new RegExp(String.raw`\bfrom\s+([^,.;\n]+?)${PAYEE_END}`, 'i'),
  new RegExp(String.raw`\bfor\s+([^,.;\n]+?)(?=\s+(?:on\s+\d|dt\b|dated\b|via\b|using\b|ref\b|txn\b|upi\b)|[.,;\n]|$)`, 'i'),
];

const CATEGORY_HINTS = [
  [/swiggy|zomato|restaurant|cafe|coffee|dominos|pizza|food|eat/i, 'Food & Dining'],
  [/bigbasket|grocery|dmart|supermarket|mart\b/i, 'Groceries'],
  [/uber|ola\b|metro|fuel|petrol|diesel|cab|irctc|railway|fastag/i, 'Transportation'],
  [/amazon|flipkart|myntra|shopping|store|mall/i, 'Shopping'],
  [/netflix|spotify|prime video|subscription/i, 'Subscriptions'],
  [/pharmacy|hospital|clinic|medical/i, 'Healthcare'],
  [/\brent\b|landlord/i, 'Rent'],
  [/electricity|water bill|broadband|airtel|\bjio\b|bill/i, 'Bills & Utilities'],
  [/salary|payroll/i, 'Salary'],
  [/mutual fund|zerodha|groww|\bsip\b|invest/i, 'Investments'],
];

/**
 * Sender IDs -> the bank they belong to. The app knows 183 banks in
 * parser-core; these are the common sender codes, and anything else keeps its
 * sender code as the label (grouping still works).
 */
/** The catch-all group for senders no bank could be recognised from. */
export const POSSIBLY_NON_BANKING = 'Possibly non-banking';

const KNOWN_BANKS = {
  HDFC: 'HDFC Bank',
  HDFCBK: 'HDFC Bank',
  HDFCCARD: 'HDFC Bank',
  ICICI: 'ICICI Bank',
  ICICIB: 'ICICI Bank',
  SBI: 'SBI',
  SBINB: 'SBI',
  SBIINB: 'SBI',
  SBIUPI: 'SBI',
  SBICARD: 'SBI Card',
  AXIS: 'Axis Bank',
  AXISB: 'Axis Bank',
  AXISBK: 'Axis Bank',
  KOTAK: 'Kotak Bank',
  KOTAKB: 'Kotak Bank',
  KKBK: 'Kotak Bank',
  YES: 'Yes Bank',
  YESBNK: 'Yes Bank',
  IDFC: 'IDFC First',
  IDFCB: 'IDFC First',
  IDFCFB: 'IDFC First',
  INDUS: 'IndusInd',
  INDUSB: 'IndusInd',
  BOB: 'Bank of Baroda',
  PNB: 'PNB',
  CANBNK: 'Canara Bank',
  UNIONB: 'Union Bank',
  FED: 'Federal Bank',
  FEDB: 'Federal Bank',
  RBLBNK: 'RBL Bank',
  BANDHN: 'Bandhan Bank',
  AUBANK: 'AU Small Finance',
  PAYTM: 'Paytm',
  PPAY: 'PhonePe',
  PHONPE: 'PhonePe',
  GPAY: 'Google Pay',
  AMAZON: 'Amazon Pay',
  BHIM: 'BHIM',
  JUPITER: 'Jupiter',
  SLICE: 'Slice',
  CRED: 'CRED',
  ONECARD: 'OneCard',
  AIRTEL: 'Airtel Payments',
  JIOPY: 'JioPay',
  NAVI: 'Navi',
  DBS: 'DBS Bank',
  DBSBANK: 'DBS Bank',
  SCB: 'Standard Chartered',
  HSBC: 'HSBC',
  CITI: 'Citi',
  CITIB: 'Citi',
  AMEX: 'American Express',
  BAJAJ: 'Bajaj Finance',
  BAJAJF: 'Bajaj Finance',
  TATA: 'Tata',
  TATANE: 'Tata',
};

const BANK_BODY_HINTS = [
  [/hdfc/i, 'HDFC Bank'],
  [/icici/i, 'ICICI Bank'],
  [/state bank of india|\bsbi\b/i, 'SBI'],
  [/\baxis\b/i, 'Axis Bank'],
  [/kotak/i, 'Kotak Bank'],
  [/yes bank/i, 'Yes Bank'],
  [/idfc/i, 'IDFC First'],
  [/indusind/i, 'IndusInd'],
  [/bank of baroda/i, 'Bank of Baroda'],
  [/punjab national|\bpnb\b/i, 'PNB'],
  [/canara/i, 'Canara Bank'],
  [/union bank/i, 'Union Bank'],
  [/federal bank/i, 'Federal Bank'],
  [/\brbl\b/i, 'RBL Bank'],
  [/bandhan/i, 'Bandhan Bank'],
  [/paytm/i, 'Paytm'],
  [/phonepe/i, 'PhonePe'],
  [/google pay/i, 'Google Pay'],
  [/amazon pay/i, 'Amazon Pay'],
  [/airtel/i, 'Airtel Payments'],
  [/\bjio\b/i, 'JioPay'],
  [/dbs/i, 'DBS Bank'],
  [/standard chartered/i, 'Standard Chartered'],
  [/hsbc/i, 'HSBC'],
  [/citibank|\bciti\b/i, 'Citi'],
  [/american express|amex/i, 'American Express'],
];

/**
 * Best-effort bank for a message: the sender code first (operator prefixes
 * like `VM-` stripped), then a bank named in the body, then the sender itself.
 */
export function bankNameFor(address, body = '') {
  const raw = String(address ?? '').trim().toUpperCase();
  const code = raw
    .replace(/^[A-Z]{2}-/, '')
    .replace(/[-_][A-Z]$/, '')
    .replace(/\s+/g, '');
  if (code && KNOWN_BANKS[code]) return KNOWN_BANKS[code];
  if (code) {
    const known = Object.keys(KNOWN_BANKS)
      .sort((a, b) => b.length - a.length)
      .find((key) => code.startsWith(key));
    if (known) return KNOWN_BANKS[known];
  }
  for (const [pattern, name] of BANK_BODY_HINTS) {
    if (pattern.test(String(body ?? ''))) return name;
  }
  // No bank recognised from the sender or the text: one shared group, so the
  // preview shows a single inspectable pill instead of dozens of "Sender xxx".
  return POSSIBLY_NON_BANKING;
}

function detectCurrency(message) {
  for (const [pattern, code] of CURRENCY_HINTS) if (pattern.test(message)) return code;
  return null;
}

function detectAmount(message) {
  for (const pattern of AMOUNT_RES) {
    const match = message.match(pattern);
    if (match) return match[1];
  }
  return null;
}

/**
 * The balance the message states, if any: { amountMinor, currency }.
 * A balance is authoritative, so the opening-balance flow prefers it.
 */
export function parseStatedBalance(body, { defaultCurrency = 'INR' } = {}) {
  const message = String(body ?? '').replace(/\s+/g, ' ').trim();
  if (!message) return null;
  for (const pattern of STATED_BALANCE_RES) {
    const match = message.match(pattern);
    if (!match) continue;
    const amount = parseAmount(match[1]);
    if (amount == null) continue;
    const currency = detectCurrency(message) ?? defaultCurrency;
    return { amountMinor: toMinor(amount, currency), currency };
  }
  return null;
}

function cleanMerchant(candidate) {
  const value = String(candidate ?? '')
    .replace(/\s+/g, ' ')
    .replace(/^(vpa|upi|pos|merchant)\s+/i, '')
    .replace(/[.,;:]+$/, '')
    .trim();
  if (value.length < 2) return '';
  if (/^(a\/c|account|acct|card|your account|the account)\b/i.test(value)) return '';
  if (/^[x*\d\s.-]+$/i.test(value)) return '';
  // Boilerplate, not a counterparty: "…subject to clearing" used to be read as
  // the merchant "clearing" by the "to …" pattern.
  if (/^(clearing|cheque|subject to clearing|avl\.? bal|balance)\b/i.test(value)) return '';
  return value.slice(0, 60);
}

/**
 * The bank's trailing boilerplate is removed before the merchant patterns run,
 * so "to clearing" is never mistaken for a payee.
 */
export function stripBankBoilerplate(message) {
  // Line breaks are kept: some messages put the narration on its own line.
  return String(message ?? '')
    .replace(/cheque deposits? in a\/?c are subject to clearing\.?/gi, ' ')
    .replace(/\bsubject to clearing\b/gi, ' ')
    .replace(/[^\S\r\n]+/g, ' ')
    .trim();
}

/**
 * The counterparty from a narration line when no "at/to/from/for" pattern
 * matched: "ACH-DR-BD-BSE Limited-123456" -> "BSE Limited". Skips the amount,
 * account and date lines, and anything without words.
 */
function narrationMerchant(message) {
  for (const line of String(message).split(/\r?\n/)) {
    let value = line.trim();
    if (!value) continue;
    if (/\b(a\/c|account|acct|card)\b/i.test(value)) continue;
    if (/https?:|www\./i.test(value)) continue;
    // Drop a leading "Debit INR 5000" so the narration after it can be read.
    value = value
      .replace(/^(debit|credit|dr|cr)\b[\s:-]*/i, '')
      .replace(/^(?:inr|rs\.?|₹|\$|aed|usd|eur|gbp)\s*[\d,]+(?:\.\d{1,2})?\s*/i, '')
      .replace(/^[\d,]+(?:\.\d{1,2})?\s*/, '')
      .trim();
    // Cut instruction tails: "… WhatsApp BAL to 91…", "Not You? SMS BLOCKALL…".
    const cut = value.search(
      /\b(?:whatsapp|bal\s+to|to\s+\d{6,}|not\s+you|sms|blockall|cust\s*id|call|click|visit)\b/i,
    );
    if (cut > 0) value = value.slice(0, cut).trim();
    if (!value) continue;
    if (/^[\d\s.,:/()-]+$/.test(value)) continue;
    if (!/[a-z]{3}/i.test(value)) continue;
    const cleaned = value
      // Code chains in front of the payee: ACH-DR-BD-, NEFT-Cr-, IMPS/...
      .replace(/^(?:[A-Za-z]{2,4}[-/ ]){1,3}(?=[A-Za-z])/, '')
      // A trailing reference token: -TXVN, /123456.
      .replace(/[-/][A-Z0-9]{3,}$/, '')
      .trim();
    const merchant = cleanMerchant(cleaned);
    if (merchant) return merchant;
  }
  return '';
}

function detectMerchant(message) {
  const source = stripBankBoilerplate(message);
  for (const pattern of MERCHANT_RES) {
    const match = source.match(pattern);
    if (!match) continue;
    const merchant = cleanMerchant(match[1]);
    if (merchant) return merchant;
  }
  return narrationMerchant(source);
}

function guessCategory(merchant, message, type) {
  const haystack = `${merchant} ${message}`;
  for (const [pattern, category] of CATEGORY_HINTS) {
    if (pattern.test(haystack)) return category;
  }
  return type === 'INCOME' ? 'Income' : 'Others';
}

/**
 * Why a message was or wasn't read, for the import preview:
 * null when it became a transaction, else a short reason.
 * @returns {{ draft: object|null, reason: string|null }}
 */
export function bankSmsVerdict(body, { defaultCurrency = 'INR', timestamp = null } = {}) {
  // Line breaks are kept (only runs of other whitespace collapse): multiline
  // messages put the account on one line and the narration on another, and
  // flattening them let the account line hide the payee.
  const message = String(body ?? '').replace(/[^\S\r\n]+/g, ' ').trim();
  if (!message) return { draft: null, reason: 'empty message' };
  if (SKIP.test(message)) return { draft: null, reason: 'OTP or code message' };
  if (CREDIT_CARD_PAYMENT.test(message)) return { draft: null, reason: 'credit card bill payment' };
  if (MANDATE_NOTICE.test(message) && MANDATE_EVENT.test(message)) {
    return { draft: null, reason: 'mandate notification' };
  }

  const amount = parseAmount(detectAmount(message));
  if (!amount || amount <= 0) return { draft: null, reason: 'no amount found' };

  // An offer ("instant loan of Rs 50,000 ... click to avail ... offer ends") is
  // not a transaction: without a real debit/credit verb it is skipped.
  if (PROMO.test(message) && !STRONG_TXN.test(message)) {
    return { draft: null, reason: 'offer or promo, no transaction verb' };
  }

  // "Credit Card"/"Debit Card" name the product, not the direction: "instant
  // loan ... on Axis Bank Credit Card" is not money in.
  const direction = message.replace(/\b(credit|debit)\s+card\b/gi, ' ');
  const isDebit = DEBIT.test(direction);
  const isCredit = CREDIT.test(direction);
  if (!isDebit && !isCredit) {
    return { draft: null, reason: 'no debit/credit word' };
  }
  const type = isDebit ? 'EXPENSE' : 'INCOME';

  const currency = detectCurrency(message) ?? defaultCurrency;
  const merchant = detectMerchant(message);
  const accountMatch = ACCOUNT_RES.map((pattern) => message.match(pattern)).find(Boolean);
  const accountLast4 = accountMatch?.[1]?.slice(-4) ?? null;

  const dateMatch = message.match(DATE_TOKEN);
  const dateToken = dateMatch?.[1];
  let parsedDate = dateToken ? parseFlexibleDate(dateToken) : null;
  let hadOwnTime = false;
  if (parsedDate && dateMatch) {
    // A time right after the date ("12-11-26 10:30") belongs to it.
    const after = message.slice(dateMatch.index + dateMatch[0].length);
    const time = after.match(/^\s*(\d{1,2}:\d{2}(?::\d{2})?)\s*(am|pm)?/i);
    if (time) {
      parsedDate = parseFlexibleDate(`${dateToken} ${time[1]}${time[2] ? ` ${time[2]}` : ''}`) ?? parsedDate;
      hadOwnTime = true;
    }
  }
  let dateTime;
  if (parsedDate) {
    // The message's own time wins; the export's timestamp fills it otherwise.
    if (timestamp && !hadOwnTime) {
      const time = new Date(Number(timestamp));
      parsedDate.setHours(time.getHours(), time.getMinutes(), 0, 0);
    }
    dateTime = toISODateTime(parsedDate);
  } else if (timestamp) {
    dateTime = toISODateTime(new Date(Number(timestamp)));
  } else {
    dateTime = toISODateTime(new Date());
  }

  const stated = parseStatedBalance(message, { defaultCurrency });
  return {
    reason: null,
    draft: {
      amountMinor: toMinor(amount, currency),
      currency,
      type,
      merchant: merchant || 'Bank SMS',
      category: guessCategory(merchant, message, type),
      dateTime,
      accountLast4,
      note: '',
      tags: [],
      source: 'SMS',
      // A balance the bank stated at this point: the opening-balance flow
      // prefers it over any figure it would have to back-solve.
      statedBalance: stated ? { ...stated, asOf: dateTime } : null,
    },
  };
}

/**
 * Reads one bank message.
 * @returns {object|null} a transaction input, or null when the message isn't
 *   a confident transaction (OTP, promo, no amount, no debit/credit word).
 */
export function parseBankSms(body, options = {}) {
  return bankSmsVerdict(body, options).draft;
}

/**
 * Turns exported messages into drafts, grouped by bank.
 * @returns {{ drafts: object[], skipped: number, total: number,
 *   banks: { bank: string, messages: number, drafts: number }[] }}
 */
export function smsMessagesToTransactions(messages, { defaultCurrency = 'INR' } = {}) {
  const drafts = [];
  const byBank = new Map();
  const skippedByBank = new Map();
  let skipped = 0;
  for (const message of messages ?? []) {
    const bank = bankNameFor(message?.sender, message?.body);
    const group = byBank.get(bank) ?? { bank, messages: 0, drafts: 0, senders: new Set() };
    group.messages++;
    if (message?.sender) group.senders.add(String(message.sender).toUpperCase());
    const { draft, reason } = bankSmsVerdict(message?.body ?? '', {
      defaultCurrency,
      timestamp: message?.timestamp ?? null,
    });
    if (draft) {
      draft.bank = bank;
      // Keep the message itself so the edit screen can show it later.
      draft.smsBody = String(message?.body ?? '');
      draft.smsSender = String(message?.sender ?? '');
      drafts.push(draft);
      group.drafts++;
    } else {
      skipped++;
      const rows = skippedByBank.get(bank) ?? [];
      rows.push({ body: String(message?.body ?? ''), sender: String(message?.sender ?? ''), reason });
      skippedByBank.set(bank, rows);
    }
    byBank.set(bank, group);
  }
  const banks = [...byBank.values()]
    .map((group) => ({ ...group, senders: [...group.senders] }))
    .sort((a, b) => {
      // The catch-all goes last: it is the group to inspect, not to lead with.
      if (a.bank === POSSIBLY_NON_BANKING) return 1;
      if (b.bank === POSSIBLY_NON_BANKING) return -1;
      return b.drafts - a.drafts || b.messages - a.messages;
    });
  return { drafts, skipped, total: (messages ?? []).length, banks, skippedByBank };
}
