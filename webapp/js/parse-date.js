/**
 * Parses the many date shapes found in bank statements and SMS:
 * 2026-11-12, 12/11/2026, 12-11-26, 12 Nov 2026, Nov 12, 2026, 20261112,
 * each with an optional time. Day-first when the numbers are ambiguous, as
 * most bank messages outside the US write it.
 */
export function parseFlexibleDate(text) {
  const value = String(text ?? '').trim();
  if (!value) return null;

  const timeMatch = value.match(/(\d{1,2}):(\d{2})(?::(\d{2}))?\s*(am|pm)?/i);
  const applyTime = (date) => {
    if (timeMatch) {
      let hours = Number(timeMatch[1]);
      const minutes = Number(timeMatch[2]);
      const meridiem = timeMatch[4]?.toLowerCase();
      if (meridiem === 'pm' && hours < 12) hours += 12;
      if (meridiem === 'am' && hours === 12) hours = 0;
      date.setHours(hours, minutes, Number(timeMatch[3] || 0), 0);
    } else {
      date.setHours(12, 0, 0, 0);
    }
    return date;
  };

  const cleaned = value.replace(/(\d{1,2}):(\d{2})(?::(\d{2}))?\s*(am|pm)?/i, '').trim();

  let match = cleaned.match(/(\d{4})-(\d{1,2})-(\d{1,2})/);
  if (match) return applyTime(new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3])));

  match = cleaned.match(/(\d{4})(\d{2})(\d{2})/);
  if (match) return applyTime(new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3])));

  match = cleaned.match(/(\d{1,2})[./-](\d{1,2})[./-](\d{2,4})/);
  if (match) {
    const first = Number(match[1]);
    const second = Number(match[2]);
    let year = Number(match[3]);
    if (year < 100) year += year < 70 ? 2000 : 1900;
    // Day-first unless the second number can only be a day.
    if (first <= 12 && second <= 12) {
      return applyTime(new Date(year, second - 1, first));
    }
    if (second > 12) return applyTime(new Date(year, first - 1, second));
    return applyTime(new Date(year, second - 1, first));
  }

  const monthNames = ['jan', 'feb', 'mar', 'apr', 'may', 'jun', 'jul', 'aug', 'sep', 'oct', 'nov', 'dec'];
  match = cleaned.match(/(\d{1,2})\s+([A-Za-z]{3,})\s+(\d{2,4})/);
  if (match) {
    const month = monthNames.indexOf(match[2].slice(0, 3).toLowerCase());
    if (month >= 0) {
      let year = Number(match[3]);
      if (year < 100) year += 2000;
      return applyTime(new Date(year, month, Number(match[1])));
    }
  }
  match = cleaned.match(/([A-Za-z]{3,})\s+(\d{1,2}),?\s+(\d{2,4})/);
  if (match) {
    const month = monthNames.indexOf(match[1].slice(0, 3).toLowerCase());
    if (month >= 0) {
      let year = Number(match[3]);
      if (year < 100) year += 2000;
      return applyTime(new Date(year, month, Number(match[2])));
    }
  }

  const fallback = new Date(value);
  return Number.isNaN(fallback.getTime()) ? null : applyTime(fallback);
}
