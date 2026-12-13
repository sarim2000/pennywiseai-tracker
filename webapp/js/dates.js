/** Date helpers for PennyWise Web. Everything is local time, ISO strings in storage. */

export const DAY_MS = 24 * 60 * 60 * 1000;
export const MONTH_NAMES = [
  'January',
  'February',
  'March',
  'April',
  'May',
  'June',
  'July',
  'August',
  'September',
  'October',
  'November',
  'December',
];
export const MONTH_SHORT = MONTH_NAMES.map((name) => name.slice(0, 3));
export const WEEKDAY_SHORT = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
export const WEEKDAY_LONG = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];

const pad = (n) => String(n).padStart(2, '0');

export function parseDate(value) {
  if (value instanceof Date) return new Date(value.getTime());
  if (typeof value === 'number') return new Date(value);
  return new Date(value);
}

/** YYYY-MM-DD in local time. */
export function toISODate(value) {
  const d = parseDate(value);
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

/** YYYY-MM-DDTHH:mm local time (seconds omitted). */
export function toISODateTime(value) {
  const d = parseDate(value);
  return `${toISODate(d)}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

export function todayISODate(now = new Date()) {
  return toISODate(now);
}

export function startOfDay(value) {
  const d = parseDate(value);
  d.setHours(0, 0, 0, 0);
  return d;
}

export function endOfDay(value) {
  const d = parseDate(value);
  d.setHours(23, 59, 59, 999);
  return d;
}

export function startOfMonth(value) {
  const d = parseDate(value);
  return new Date(d.getFullYear(), d.getMonth(), 1);
}

export function endOfMonth(value) {
  const d = parseDate(value);
  return new Date(d.getFullYear(), d.getMonth() + 1, 0, 23, 59, 59, 999);
}

export function addMonths(value, count) {
  const d = parseDate(value);
  d.setMonth(d.getMonth() + count);
  return d;
}

export function addDays(value, count) {
  const d = parseDate(value);
  d.setDate(d.getDate() + count);
  return d;
}

/** Monday-first week start. */
export function startOfWeek(value) {
  const d = startOfDay(value);
  const day = (d.getDay() + 6) % 7;
  return addDays(d, -day);
}

export function daysInMonth(year, monthIndex) {
  return new Date(year, monthIndex + 1, 0).getDate();
}

export function isSameMonth(a, b) {
  const x = parseDate(a);
  const y = parseDate(b);
  return x.getFullYear() === y.getFullYear() && x.getMonth() === y.getMonth();
}

export function isToday(value) {
  return toISODate(value) === toISODate(new Date());
}

/** "Today", "Yesterday", "12 Nov 2026". */
export function formatDayLabel(value, now = new Date()) {
  const d = parseDate(value);
  const key = toISODate(d);
  const today = toISODate(now);
  const yesterday = toISODate(addDays(now, -1));
  if (key === today) return 'Today';
  if (key === yesterday) return 'Yesterday';
  const sameYear = d.getFullYear() === now.getFullYear();
  return `${d.getDate()} ${MONTH_SHORT[d.getMonth()]}${sameYear ? '' : ' ' + d.getFullYear()}`;
}

/** "12 Nov 2026". */
export function formatDate(value) {
  const d = parseDate(value);
  return `${d.getDate()} ${MONTH_SHORT[d.getMonth()]} ${d.getFullYear()}`;
}

/** "Thu, 12 Nov 2026". */
export function formatWeekdayDate(value) {
  const d = parseDate(value);
  return `${WEEKDAY_SHORT[(d.getDay() + 6) % 7]}, ${d.getDate()} ${MONTH_SHORT[d.getMonth()]} ${d.getFullYear()}`;
}

/** "12 Nov 2026, 4:30 PM". */
export function formatDateTime(value) {
  const d = parseDate(value);
  let hours = d.getHours();
  const minutes = pad(d.getMinutes());
  const suffix = hours >= 12 ? 'PM' : 'AM';
  hours = hours % 12 || 12;
  return `${formatDate(d)}, ${hours}:${minutes} ${suffix}`;
}

/** "16:30" for time inputs. */
export function formatTime(value) {
  const d = parseDate(value);
  return `${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

/** "November 2026". */
export function formatMonthYear(value) {
  const d = parseDate(value);
  return `${MONTH_NAMES[d.getMonth()]} ${d.getFullYear()}`;
}

/** "Nov". */
export function formatMonthShort(value) {
  return MONTH_SHORT[parseDate(value).getMonth()];
}

/** Epoch millis for an ISO date (date only means local midnight). */
export function toMillis(value) {
  if (!value) return 0;
  if (typeof value === 'number') return value;
  if (/^\d{4}-\d{2}-\d{2}$/.test(value)) {
    const [y, m, d] = value.split('-').map(Number);
    return new Date(y, m - 1, d).getTime();
  }
  return parseDate(value).getTime();
}

export const PERIODS = [
  { key: 'THIS_MONTH', label: 'This month' },
  { key: 'LAST_MONTH', label: 'Last month' },
  { key: 'LAST_3_MONTHS', label: '3 months' },
  { key: 'THIS_YEAR', label: 'This year' },
  { key: 'ALL', label: 'All time' },
];

/** The [start, end] (inclusive) range for a named period, or null for ALL. */
export function periodRange(key, now = new Date()) {
  switch (key) {
    case 'THIS_MONTH':
      return [startOfMonth(now), endOfMonth(now)];
    case 'LAST_MONTH': {
      const last = addMonths(now, -1);
      return [startOfMonth(last), endOfMonth(last)];
    }
    case 'LAST_3_MONTHS':
      return [startOfMonth(addMonths(now, -2)), endOfMonth(now)];
    case 'THIS_YEAR':
      return [new Date(now.getFullYear(), 0, 1), new Date(now.getFullYear(), 11, 31, 23, 59, 59, 999)];
    default:
      return null;
  }
}

/** The last N months, oldest first, as [{start, end, key}]. */
export function lastMonths(count, now = new Date()) {
  const out = [];
  for (let i = count - 1; i >= 0; i--) {
    const d = addMonths(now, -i);
    out.push({
      start: startOfMonth(d),
      end: endOfMonth(d),
      key: `${d.getFullYear()}-${pad(d.getMonth() + 1)}`,
      date: startOfMonth(d),
    });
  }
  return out;
}
