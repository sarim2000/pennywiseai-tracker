/**
 * Money in PennyWise Web.
 *
 * Amounts are stored as integer minor units (paise, cents, ...) tagged with a
 * currency code, never as bare floats: `{ amountMinor, currency }`. Totals are
 * always per currency (`sumByCurrency`), because "500 INR + 10 USD" is not 510
 * of anything. This mirrors the Android app's BigDecimal + currency-tagged
 * Money rules (AGENTS.md hard constraints 1 and 2).
 */

export const MASK = '••••';

export const CURRENCIES = {
  INR: { symbol: '₹', decimals: 2, name: 'Indian Rupee' },
  USD: { symbol: '$', decimals: 2, name: 'US Dollar' },
  EUR: { symbol: '€', decimals: 2, name: 'Euro' },
  GBP: { symbol: '£', decimals: 2, name: 'Pound Sterling' },
  AED: { symbol: 'د.إ', decimals: 2, name: 'UAE Dirham' },
  NPR: { symbol: '₨', decimals: 2, name: 'Nepalese Rupee' },
  THB: { symbol: '฿', decimals: 2, name: 'Thai Baht' },
  NGN: { symbol: '₦', decimals: 2, name: 'Nigerian Naira' },
  SAR: { symbol: '﷼', decimals: 2, name: 'Saudi Riyal' },
  TZS: { symbol: 'TSh', decimals: 2, name: 'Tanzanian Shilling' },
  BDT: { symbol: '৳', decimals: 2, name: 'Bangladeshi Taka' },
  EGP: { symbol: 'E£', decimals: 2, name: 'Egyptian Pound' },
  JOD: { symbol: 'JD', decimals: 3, name: 'Jordanian Dinar' },
  MZN: { symbol: 'MT', decimals: 2, name: 'Mozambican Metical' },
  KES: { symbol: 'Ksh', decimals: 2, name: 'Kenyan Shilling' },
  QAR: { symbol: 'ر.ق', decimals: 2, name: 'Qatari Riyal' },
  PKR: { symbol: '₨', decimals: 2, name: 'Pakistani Rupee' },
  TRY: { symbol: '₺', decimals: 2, name: 'Turkish Lira' },
  RUB: { symbol: '₽', decimals: 2, name: 'Russian Ruble' },
  CZK: { symbol: 'Kč', decimals: 2, name: 'Czech Koruna' },
  OMR: { symbol: 'ر.ع.', decimals: 3, name: 'Omani Rial' },
  COP: { symbol: '$', decimals: 2, name: 'Colombian Peso' },
  BYN: { symbol: 'Br', decimals: 2, name: 'Belarusian Ruble' },
  LKR: { symbol: 'Rs', decimals: 2, name: 'Sri Lankan Rupee' },
  IRR: { symbol: '﷼', decimals: 2, name: 'Iranian Rial' },
  JPY: { symbol: '¥', decimals: 0, name: 'Japanese Yen' },
  KRW: { symbol: '₩', decimals: 0, name: 'South Korean Won' },
  CNY: { symbol: '¥', decimals: 2, name: 'Chinese Yuan' },
  AUD: { symbol: 'A$', decimals: 2, name: 'Australian Dollar' },
  CAD: { symbol: 'C$', decimals: 2, name: 'Canadian Dollar' },
  SGD: { symbol: 'S$', decimals: 2, name: 'Singapore Dollar' },
  CHF: { symbol: 'CHF', decimals: 2, name: 'Swiss Franc' },
  ZAR: { symbol: 'R', decimals: 2, name: 'South African Rand' },
  BRL: { symbol: 'R$', decimals: 2, name: 'Brazilian Real' },
  MXN: { symbol: 'MX$', decimals: 2, name: 'Mexican Peso' },
  IDR: { symbol: 'Rp', decimals: 2, name: 'Indonesian Rupiah' },
  MYR: { symbol: 'RM', decimals: 2, name: 'Malaysian Ringgit' },
  PHP: { symbol: '₱', decimals: 2, name: 'Philippine Peso' },
  VND: { symbol: '₫', decimals: 0, name: 'Vietnamese Dong' },
  ETB: { symbol: 'ብር', decimals: 2, name: 'Ethiopian Birr' },
};

export const DEFAULT_CURRENCY = 'INR';

export function currencyMeta(code) {
  const upper = String(code || DEFAULT_CURRENCY).toUpperCase();
  return CURRENCIES[upper] ?? { symbol: upper + ' ', decimals: 2, name: upper };
}

export function currencyCodes() {
  return Object.keys(CURRENCIES).sort();
}

/** Number of decimal places (2 for most, 3 for JOD/OMR, 0 for JPY/KRW/VND). */
export function decimalsFor(code) {
  return currencyMeta(code).decimals;
}

/**
 * Parses user text ("₹1,234.50", "1 234,50", "-12.5") into a major-unit number.
 * Returns null when there are no digits.
 */
export function parseAmount(text) {
  if (typeof text === 'number') return Number.isFinite(text) ? text : null;
  if (text == null) return null;
  let s = String(text).trim();
  if (!s) return null;
  const negative = /^-/.test(s) || /^\(.*\)$/.test(s);
  // Keep digits, separators and the decimal point only.
  s = s.replace(/[^\d.,]/g, '');
  if (!s) return null;
  const lastDot = s.lastIndexOf('.');
  const lastComma = s.lastIndexOf(',');
  if (lastDot >= 0 && lastComma >= 0) {
    // Both present: the later one is the decimal separator.
    if (lastDot > lastComma) s = s.replace(/,/g, '');
    else s = s.replace(/\./g, '').replace(',', '.');
  } else if (lastComma >= 0) {
    // Only commas: 3 digits after the last one look like thousands.
    const after = s.length - lastComma - 1;
    s = after === 3 ? s.replace(/,/g, '') : s.replace(',', '.');
  }
  const n = Number(s);
  if (!Number.isFinite(n)) return null;
  return negative ? -n : n;
}

/** Major units -> integer minor units for a currency. */
export function toMinor(major, code) {
  const factor = 10 ** decimalsFor(code);
  return Math.round((Number(major) || 0) * factor);
}

/** Integer minor units -> major units. */
export function fromMinor(minor, code) {
  const factor = 10 ** decimalsFor(code);
  return (Number(minor) || 0) / factor;
}

/**
 * Formats minor units for display. `masked` renders the privacy mask.
 * `signPrefix` is "+" / "-" / "" and is applied before the symbol, as the app
 * does. Locale is injectable so tests are deterministic.
 */
export function formatMinor(minor, code, options = {}) {
  const { masked = false, signPrefix = '', locale = undefined } = options;
  if (masked) return MASK;
  const currency = String(code || DEFAULT_CURRENCY).toUpperCase();
  const meta = currencyMeta(currency);
  const value = fromMinor(minor, currency);
  let body;
  try {
    body = new Intl.NumberFormat(locale, {
      style: 'currency',
      currency,
      minimumFractionDigits: meta.decimals,
      maximumFractionDigits: meta.decimals,
      currencyDisplay: 'narrowSymbol',
    }).format(Math.abs(value));
  } catch {
    body = `${meta.symbol}${Math.abs(value).toFixed(meta.decimals)}`;
  }
  const negative = minor < 0;
  const sign = signPrefix || (negative ? '-' : '');
  return `${sign}${body}`;
}

/** Formats a major-unit amount (e.g. a budget limit typed by the user). */
export function formatMajor(amount, code, options = {}) {
  return formatMinor(toMinor(amount, code), code, options);
}

/** The raw, unformatted text of a minor amount for an input field. */
export function minorToInput(minor, code) {
  return fromMinor(minor, code).toFixed(decimalsFor(code));
}

/**
 * Totals a list per currency, in integer minor units:
 * Map<currency, minor>. Never adds across currencies.
 */
export function sumByCurrency(items, options = {}) {
  const { amountOf = (item) => item.amountMinor, currencyOf = (item) => item.currency } = options;
  const totals = new Map();
  for (const item of items) {
    const amount = Number(amountOf(item)) || 0;
    const currency = String(currencyOf(item) || DEFAULT_CURRENCY).toUpperCase();
    totals.set(currency, (totals.get(currency) ?? 0) + amount);
  }
  return totals;
}

/**
 * One line per currency, e.g. ["₹1,200", "$30.00"], biggest absolute figure
 * first. Empty when there is nothing to show.
 */
export function formatTotalsByCurrency(totals, options = {}) {
  const { masked = false, signPrefix = '', locale = undefined } = options;
  return [...totals.entries()]
    .filter(([, amount]) => amount !== 0)
    .sort((a, b) => Math.abs(b[1]) - Math.abs(a[1]) || a[0].localeCompare(b[0]))
    .map(([code, amount]) =>
      formatMinor(amount, code, {
        masked,
        signPrefix: amount < 0 ? '-' : signPrefix,
        locale,
      }),
    );
}

/**
 * The single figure for a list, when (and only when) it is all one currency.
 * Returns { currency, amountMinor } or null for a mixed/empty list.
 */
export function singleCurrencyTotal(items, options = {}) {
  const totals = sumByCurrency(items, options);
  if (totals.size !== 1) return null;
  const [currency, amountMinor] = [...totals.entries()][0];
  return { currency, amountMinor };
}

/** Adds two money values, throwing on a currency mismatch (like Money.+). */
export function addMoney(a, b) {
  if (a.currency !== b.currency) {
    throw new Error(`Cannot add ${a.currency} and ${b.currency}`);
  }
  return { currency: a.currency, amountMinor: a.amountMinor + b.amountMinor };
}

/** Compares two money values of the same currency. */
export function compareMoney(a, b) {
  if (a.currency !== b.currency) {
    throw new Error(`Cannot compare ${a.currency} and ${b.currency}`);
  }
  return a.amountMinor - b.amountMinor;
}

/** Percentage of a limit used (0-100+, or 0 when the limit is 0). */
export function percentUsed(spentMinor, limitMinor) {
  if (!limitMinor) return 0;
  return Math.round((spentMinor / limitMinor) * 100);
}
