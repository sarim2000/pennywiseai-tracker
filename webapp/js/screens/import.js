/** Import: paste or drop a bank CSV, map its columns, preview, import. */

import { formatDayLabel, toISODateTime } from '../dates.js';
import { formatMinor, parseAmount, toMinor } from '../money.js';
import { parseFlexibleDate } from '../parse-date.js';
import { createTransactionMatcher } from '../duplicates.js';
import { promptOpeningBalances } from '../opening-balance.js';
import { POSSIBLY_NON_BANKING, parseSmsMessages, smsMessagesToTransactions } from '../sms-import.js';
import { avatar, emptyState, html, raw, sectionHeader } from '../ui.js';
import { icon } from '../icons.js';

// Kept between renders of this screen (the router re-renders on store changes).
let pending = null;
let pendingSms = null;

export function resetImport() {
  pending = null;
  pendingSms = null;
}

/** RFC-4180-ish CSV parser: quotes, escaped quotes, CRLF, BOM, blank rows. */
export function parseCsv(text) {
  const src = String(text ?? '').replace(/^\uFEFF/, '');
  const rows = [];
  let row = [];
  let field = '';
  let inQuotes = false;
  for (let i = 0; i < src.length; i++) {
    const ch = src[i];
    if (inQuotes) {
      if (ch === '"') {
        if (src[i + 1] === '"') {
          field += '"';
          i++;
        } else {
          inQuotes = false;
        }
      } else {
        field += ch;
      }
    } else if (ch === '"') {
      inQuotes = true;
    } else if (ch === ',') {
      row.push(field);
      field = '';
    } else if (ch === '\n') {
      row.push(field);
      rows.push(row);
      row = [];
      field = '';
    } else if (ch !== '\r') {
      field += ch;
    }
  }
  if (field.length || row.length) {
    row.push(field);
    rows.push(row);
  }
  return rows.filter((cells) => cells.some((cell) => cell.trim() !== ''));
}

const FIELD_ALIASES = {
  date: ['date', 'transaction date', 'txn date', 'value date', 'posted date', 'posting date', 'trans date', 'timestamp', 'time'],
  merchant: ['merchant', 'description', 'narration', 'particulars', 'details', 'payee', 'name', 'remark', 'transaction details'],
  amount: ['amount', 'transaction amount', 'value', 'amt', 'amount (inr)', 'amount (usd)'],
  debit: ['debit', 'withdrawal', 'withdrawn', 'dr', 'debit (dr)', 'money out', 'spent'],
  credit: ['credit', 'deposit', 'deposited', 'cr', 'credit (cr)', 'money in', 'received'],
  currency: ['currency', 'ccy', 'curr'],
  category: ['category', 'tag'],
  type: ['type', 'transaction type', 'dr/cr', 'debit/credit', 'direction'],
  note: ['note', 'notes', 'memo', 'remarks', 'comment'],
};

const normalizeHeader = (header) => String(header).trim().toLowerCase().replace(/[_]+/g, ' ').replace(/\s+/g, ' ');

/** Guesses which column holds each field, by header name. */
export function autoMapping(headers) {
  const mapping = {};
  const used = new Set();
  for (const [field, aliases] of Object.entries(FIELD_ALIASES)) {
    const index = headers.findIndex((header, i) => !used.has(i) && aliases.includes(normalizeHeader(header)));
    if (index >= 0) {
      mapping[field] = index;
      used.add(index);
    }
  }
  // Description doubles as merchant and note; if note has nothing, reuse it.
  if (mapping.note == null && mapping.merchant != null) mapping.note = mapping.merchant;
  return mapping;
}

// Kept exported from here for existing callers/tests; the parser lives in
// js/parse-date.js so the SMS importer can share it without a cycle.
export { parseFlexibleDate } from '../parse-date.js';

const get = (row, mapping, field) => {
  const index = mapping[field];
  return index == null || index < 0 ? '' : String(row[index] ?? '').trim();
};

/** Turns mapped CSV rows into transaction inputs. Rows without a date/amount are skipped. */
export function rowsToTransactions(rows, mapping, settings = {}) {
  const out = [];
  for (const row of rows) {
    const date = parseFlexibleDate(get(row, mapping, 'date'));
    if (!date) continue;
    let amount = parseAmount(get(row, mapping, 'amount'));
    const debit = parseAmount(get(row, mapping, 'debit'));
    const credit = parseAmount(get(row, mapping, 'credit'));
    let type = 'EXPENSE';
    if (debit != null && debit !== 0) {
      amount = Math.abs(debit);
      type = 'EXPENSE';
    } else if (credit != null && credit !== 0) {
      amount = Math.abs(credit);
      type = 'INCOME';
    } else if (amount != null) {
      if (amount < 0) {
        amount = Math.abs(amount);
        type = 'EXPENSE';
      } else if (/credit|income|received|deposit|\bcr\b/i.test(get(row, mapping, 'type'))) {
        type = 'INCOME';
      }
    }
    if (!amount || amount <= 0) continue;
    const currency = (get(row, mapping, 'currency') || settings.currency || 'INR').toUpperCase().slice(0, 3);
    const merchant = get(row, mapping, 'merchant') || 'Imported';
    const category = get(row, mapping, 'category') || (type === 'INCOME' ? 'Income' : 'Others');
    out.push({
      amountMinor: toMinor(amount, currency),
      currency,
      type,
      merchant,
      category,
      dateTime: toISODateTime(date),
      note: get(row, mapping, 'note'),
      source: 'IMPORT',
    });
  }
  return out;
}

function mappingSelect(headers, mapping, field, label) {
  return html`<div class="field" style="margin-top:10px">
    <label>${label}</label>
    <select class="select" name="map_${field}">
      <option value="">Don't use</option>
      ${headers.map(
        (header, index) =>
          html`<option value="${index}" ${mapping[field] === index ? raw('selected') : ''}>${header}</option>`,
      )}
    </select>
  </div>`;
}

export default {
  id: 'import',
  title: 'Import',
  tab: 'transactions',
  header: 'push',

  render(ctx) {
    if (!pending) {
      return html`
        <div class="drop-zone" data-drop-zone tabindex="0" role="button" aria-label="Drop a CSV file here">
          ${raw(icon('upload', { size: 32 }))}
          <div class="t-title-md">Drop a CSV here</div>
          <div class="t-body-sm">or click to choose a file · bank statements and spreadsheet exports</div>
          <input type="file" id="csv-file" data-file-action="csv" accept=".csv,.txt,text/csv,text/plain" hidden />
        </div>

        <div class="section">
          ${sectionHeader('Or paste it')}
          <form data-form="csv-paste">
            <textarea class="textarea" name="csv" placeholder="date,description,amount&#10;2026-11-12,Swiggy,-450"></textarea>
            <button class="btn btn-filled" type="submit" style="margin-top:12px">Preview pasted CSV</button>
          </form>
        </div>

        <div class="section">
          ${sectionHeader('From bank SMS')}
          ${pendingSms ? smsPreview(ctx) : smsSource()}
        </div>

        <div class="section">
          ${sectionHeader('Other ways in')}
          <div class="settings-group">
            <button class="settings-row" data-action="go-backup">
              <span class="settings-icon">${raw(icon('database', { size: 20 }))}</span>
              <span class="settings-label">
                <span class="primary">Restore a PennyWise backup</span>
                <span class="secondary">Settings → Data & privacy</span>
              </span>
              ${raw(icon('chevron-right', { size: 18, className: 'chevron' }))}
            </button>
          </div>
        </div>
      `;
    }

    const mapping = pending.mapping;
    return html`
      <div class="card tight">
        <div class="row" style="gap:12px">
          <span class="avatar square">${raw(icon('table', { size: 22 }))}</span>
          <span class="grow">
            <span class="t-title-md">${pending.fileName}</span>
            <span class="t-body-sm" style="display:block">${pending.rows.length} rows · ${pending.headers.length} columns</span>
          </span>
          <button class="icon-btn" data-action="reset-import" aria-label="Start over">${raw(icon('close'))}</button>
        </div>
      </div>

      <div class="section">
        ${sectionHeader('Map columns', html`<span class="t-label-sm">${pending.columnsDetected}</span>`)}
        <form data-form="csv-import">
          <div class="card tight">
            ${mappingSelect(pending.headers, mapping, 'date', 'Date (required)')}
            ${mappingSelect(pending.headers, mapping, 'merchant', 'Merchant / description')}
            ${mappingSelect(pending.headers, mapping, 'amount', 'Amount')}
            ${mappingSelect(pending.headers, mapping, 'debit', 'Debit column (optional)')}
            ${mappingSelect(pending.headers, mapping, 'credit', 'Credit column (optional)')}
            ${mappingSelect(pending.headers, mapping, 'currency', 'Currency')}
            ${mappingSelect(pending.headers, mapping, 'category', 'Category')}
            ${mappingSelect(pending.headers, mapping, 'type', 'Type')}
            ${mappingSelect(pending.headers, mapping, 'note', 'Note')}
          </div>

          <div class="section">
            ${sectionHeader('Preview', html`<span class="t-label-sm">first rows</span>`)}
            <div class="table-wrap">
              <table class="preview">
                <thead>
                  <tr>${pending.headers.map((header) => html`<th>${header}</th>`)}</tr>
                </thead>
                <tbody>
                  ${pending.rows.slice(0, 6).map(
                    (row) => html`<tr>${pending.headers.map((_, index) => html`<td>${row[index] ?? ''}</td>`)}</tr>`,
                  )}
                </tbody>
              </table>
            </div>
          </div>

          <div class="row" style="margin-top:16px;gap:8px">
            <button class="btn btn-text" type="button" data-action="reset-import">Cancel</button>
            <span class="grow"></span>
            <button class="btn btn-filled" type="submit">Import ${pending.rows.length} rows</button>
          </div>
        </form>
      </div>
    `;
  },

  mount(ctx) {
    wireDropZone('[data-drop-zone]', '#csv-file', async (file) => {
      setPending(await file.text(), file.name);
      ctx.refresh();
    });
    wireDropZone('[data-sms-drop-zone]', '#sms-file', async (file) => {
      const state = ctx.store.getState();
      setPendingSms(await file.text(), file.name, state.settings.currency, state.transactions);
      ctx.refresh();
    });
  },

  files: {
    csv: async (file, el, ctx) => {
      setPending(await file.text(), file.name);
      ctx.refresh();
    },
    sms: async (file, el, ctx) => {
      const state = ctx.store.getState();
      setPendingSms(await file.text(), file.name, state.settings.currency, state.transactions);
      ctx.refresh();
    },
  },

  actions: {
    'reset-import': (el, event, ctx) => {
      pending = null;
      ctx.refresh();
    },
    'reset-sms': (el, event, ctx) => {
      pendingSms = null;
      ctx.refresh();
    },
    'toggle-bank': (el, event, ctx) => {
      if (!pendingSms) return;
      const bank = el.dataset.bank;
      if (pendingSms.selected.has(bank)) pendingSms.selected.delete(bank);
      else pendingSms.selected.add(bank);
      ctx.refresh();
    },
    'toggle-all-banks': (el, event, ctx) => {
      if (!pendingSms) return;
      if (pendingSms.selected.size === pendingSms.banks.length) pendingSms.selected.clear();
      else for (const bank of pendingSms.banks) pendingSms.selected.add(bank.bank);
      ctx.refresh();
    },
    'go-backup': (el, event, ctx) => ctx.navigate('settings/data'),
  },

  forms: {
    'csv-paste': (form, ctx) => {
      const text = String(new FormData(form).get('csv') || '');
      if (!text.trim()) {
        ctx.toast('Paste some CSV first');
        return;
      }
      setPending(text, 'Pasted CSV');
      ctx.refresh();
    },
    'csv-import': (form, ctx) => {
      const data = new FormData(form);
      const mapping = {};
      for (const key of Object.keys(FIELD_ALIASES)) {
        const value = data.get(`map_${key}`);
        if (value !== null && value !== '') mapping[key] = Number(value);
      }
      if (mapping.date == null) {
        ctx.toast('Pick the date column');
        return;
      }
      const list = rowsToTransactions(pending.rows, mapping, ctx.store.getState().settings);
      if (!list.length) {
        ctx.toast('No rows had a readable date and amount');
        return;
      }
      const { added, skipped } = ctx.store.importTransactions(list);
      pending = null;
      ctx.toast(`Imported ${added} transaction${added === 1 ? '' : 's'}${skipped ? ` · ${skipped} duplicate${skipped === 1 ? '' : 's'} skipped` : ''}`);
      ctx.navigate('transactions');
    },
    'sms-paste': (form, ctx) => {
      const text = String(new FormData(form).get('sms') || '');
      if (!text.trim()) {
        ctx.toast('Paste some messages first');
        return;
      }
      const state = ctx.store.getState();
      const count = setPendingSms(text, 'Pasted messages', state.settings.currency, state.transactions);
      if (!count) ctx.toast('No bank transactions found in those messages');
      ctx.refresh();
    },
    'sms-import': (form, ctx) => {
      if (!pendingSms?.drafts.length) return;
      const accounts = ctx.store.getState().accounts;
      // New rows, plus duplicates whose stored row still lacks its SMS (the
      // import backfills those).
      const chosen = pendingSms.drafts.filter(
        (draft) => pendingSms.selected.has(draft.bank) && (!draft.duplicate || draft.canBackfill),
      );
      if (!chosen.length) return;
      // Drafts carry the account tail from the SMS; link it to a real account.
      const list = chosen.map(({ accountLast4, bank, duplicate, canBackfill, ...draft }) => ({
        ...draft,
        accountId: accounts.find((account) => account.last4 === accountLast4)?.id ?? null,
      }));
      const accountIds = [...new Set(list.map((tx) => tx.accountId).filter(Boolean))];
      // The deepest bank-stated balance per account: exact, so it anchors the opening.
      const statedBalances = new Map();
      for (const draft of list) {
        if (!draft.accountId || !draft.statedBalance) continue;
        const existing = statedBalances.get(draft.accountId);
        if (!existing || draft.statedBalance.asOf < existing.asOf) {
          statedBalances.set(draft.accountId, draft.statedBalance);
        }
      }
      const backfilled = chosen.filter((draft) => draft.canBackfill).length;
      const { added, skipped, blocked } = ctx.store.importTransactions(list);
      pendingSms = null;
      const unchanged = Math.max(0, skipped - backfilled);
      const parts = [];
      if (added) parts.push(`Imported ${added} transaction${added === 1 ? '' : 's'}`);
      if (backfilled) parts.push(`${backfilled} existing updated with their SMS`);
      if (unchanged) parts.push(`${unchanged} duplicate${unchanged === 1 ? '' : 's'} skipped`);
      if (blocked) parts.push(`${blocked} blocked by a rule`);
      ctx.toast(parts.join(' · ') || 'Nothing to change');
      // An opening balance is what makes the account's figure follow what was imported.
      promptOpeningBalances(ctx, {
        accountIds,
        statedBalances,
        onDone: () => ctx.navigate('transactions'),
      });
    },
  },
};

function setPending(text, fileName) {
  const rows = parseCsv(text);
  if (!rows.length) {
    pending = null;
    return;
  }
  // Bank exports sometimes have preamble lines; use the first row that has
  // enough recognizable headers, otherwise the first row.
  let headerIndex = 0;
  for (let i = 0; i < Math.min(rows.length, 10); i++) {
    const mapping = autoMapping(rows[i]);
    if (Object.keys(mapping).length >= 2) {
      headerIndex = i;
      break;
    }
  }
  const headers = rows[headerIndex].map((header, index) => String(header).trim() || `Column ${index + 1}`);
  const dataRows = rows.slice(headerIndex + 1);
  const mapping = autoMapping(headers);
  pending = {
    fileName,
    headers,
    rows: dataRows,
    mapping,
    columnsDetected: `${Object.keys(mapping).length} columns detected`,
  };
}

// ------------------------------------------------------------------ SMS

function smsSource() {
  return html`
    <div class="card tight">
      <p class="t-body-sm">
        Export SMS from your phone as XML (SMS Backup &amp; Restore) or plain text, then drop the
        file here or paste the messages. OTP and promo messages are skipped.
      </p>
      <div
        class="drop-zone"
        data-sms-drop-zone
        tabindex="0"
        role="button"
        aria-label="Drop an SMS export"
        style="margin-top:12px;padding:24px"
      >
        ${raw(icon('chat', { size: 28 }))}
        <div class="t-title-md">Drop an SMS export</div>
        <div class="t-body-sm">XML from SMS Backup &amp; Restore, TXT, or pasted messages</div>
        <input type="file" id="sms-file" data-file-action="sms" accept=".xml,.txt,.csv,text/xml,text/plain" hidden />
      </div>
      <form data-form="sms-paste" style="margin-top:12px">
        <textarea
          class="textarea"
          name="sms"
          placeholder="Rs.450 debited from A/c XX4821 at Swiggy on 12-11-26&#10;Rs 85,000 credited to your account from ACME CORP"
        ></textarea>
        <button class="btn btn-tonal btn-sm" type="submit" style="margin-top:8px">Read pasted messages</button>
      </form>
    </div>
  `;
}

const BANK_COLORS = ['#1565C0', '#F57C00', '#10847E', '#7E57C2', '#E50914', '#5AC85A', '#FF3278', '#00BCD4'];

function truncate(text, max) {
  const value = String(text ?? '').replace(/\s+/g, ' ').trim();
  return value.length > max ? `${value.slice(0, max - 1)}…` : value;
}

/**
 * The summary line's figures for the pills currently selected:
 * found = every parsed transaction of those banks (duplicates included),
 * already = those already in the ledger, fresh = the rest,
 * notTransactions = messages of those banks that didn't parse.
 */
export function smsSelectionSummary(preview, selected = preview.selected) {
  const rows = preview.banks.filter((bank) => selected.has(bank.bank));
  return {
    found: rows.reduce((sum, bank) => sum + bank.drafts, 0),
    already: rows.reduce((sum, bank) => sum + (bank.drafts - bank.newCount), 0),
    fresh: rows.reduce((sum, bank) => sum + bank.newCount, 0),
    notTransactions: rows.reduce((sum, bank) => sum + (preview.skippedByBank?.get(bank.bank)?.length ?? 0), 0),
  };
}

function smsPreview(ctx) {
  const state = ctx.store.getState();
  const masked = state.settings.hideAmounts;
  const { fileName, drafts, total, banks, selected, skippedByBank } = pendingSms;
  const emojiFor = (name) => state.categories.find((category) => category.name === name)?.emoji ?? (name === 'Transfer' ? '⇄' : '📦');
  const chosen = drafts.filter((draft) => selected.has(draft.bank) && !draft.duplicate);
  const backfill = drafts.filter((draft) => selected.has(draft.bank) && draft.canBackfill);
  const selectedBanks = banks.filter((bank) => selected.has(bank.bank));
  const summary = smsSelectionSummary(pendingSms);
  const newTotal = summary.fresh;
  const importLabel = chosen.length
    ? `Import ${chosen.length} transaction${chosen.length === 1 ? '' : 's'}`
    : backfill.length
      ? `Attach original SMS to ${backfill.length} existing`
      : '';

  const draftRow = (draft) => html`<div class="tx-row" style="cursor:default">
    ${avatar(emojiFor(draft.category), {
      className: draft.type === 'INCOME' ? 'avatar-income' : 'avatar-expense',
    })}
    <span class="tx-main">
      <span class="tx-merchant">${draft.merchant}</span>
      <span class="tx-meta">${formatDayLabel(draft.dateTime)} · ${draft.category}${draft.accountLast4 ? ` · ••${draft.accountLast4}` : ''}</span>
    </span>
    <span class="tx-amount">
      <span class="tabular ${draft.type === 'INCOME' ? 'amount-income' : 'amount-expense'}">
        ${formatMinor(draft.amountMinor, draft.currency, {
          masked,
          signPrefix: draft.type === 'INCOME' ? '+' : '-',
        })}
      </span>
    </span>
  </div>`;

  const bankSection = (bank) => {
    const rows = drafts.filter((draft) => draft.bank === bank.bank && !draft.duplicate);
    const skippedMessages = skippedByBank?.get(bank.bank) ?? [];
    const isCatchAll = bank.bank === POSSIBLY_NON_BANKING;
    return html`<div class="card tight" style="margin-top:8px">
      <div class="row between" style="padding:2px 4px 8px">
        <span class="row" style="gap:8px">
          <span class="legend-dot" style="background:${bank.color}"></span>
          <span class="t-title-md">${bank.bank}</span>
        </span>
        <span class="t-label-sm">
          ${rows.length} transaction${rows.length === 1 ? '' : 's'}${skippedMessages.length ? ` · ${skippedMessages.length} skipped` : ''}
        </span>
      </div>
      ${rows.slice(0, 20).map(draftRow)}
      ${rows.length > 20
        ? html`<div class="t-body-sm" style="padding:6px 4px">and ${rows.length - 20} more…</div>`
        : ''}
      ${isCatchAll && skippedMessages.length
        ? html`<div class="divider"></div>
            ${skippedMessages.slice(0, 8).map(
              (message) => html`<div class="tx-row" style="cursor:default;opacity:.7">
                <span class="avatar">${raw(icon('chat', { size: 20 }))}</span>
                <span class="tx-main">
                  <span class="tx-merchant" style="font:var(--type-body-medium)">${truncate(message.body, 110)}</span>
                  <span class="tx-meta">${message.sender || 'Unknown sender'} · ${message.reason || 'not a transaction'}</span>
                </span>
              </div>`,
            )}
            ${skippedMessages.length > 8
              ? html`<div class="t-body-sm" style="padding:6px 4px">and ${skippedMessages.length - 8} more messages…</div>`
              : ''}`
        : ''}
      ${!rows.length && !(isCatchAll && skippedMessages.length)
        ? html`<div class="t-body-sm" style="padding:4px">Nothing new from this bank.</div>`
        : ''}
    </div>`;
  };

  return html`
    <div class="card tight">
      <div class="row" style="gap:12px">
        <span class="avatar square">${raw(icon('chat', { size: 22 }))}</span>
        <span class="grow">
          <span class="t-title-md">${fileName}</span>
          <span class="t-body-sm" style="display:block">${total} messages scanned</span>
        </span>
        <button class="icon-btn" data-action="reset-sms" aria-label="Start over">${raw(icon('close'))}</button>
      </div>
    </div>

    ${banks.length
      ? html`<div class="card tight" style="margin-top:8px">
          <div class="row between">
            <span class="t-title-md">${newTotal} new message${newTotal === 1 ? '' : 's'} by bank</span>
            <button class="section-action" data-action="toggle-all-banks">
              ${selected.size === banks.length ? 'Select none' : 'Select all'}
            </button>
          </div>
          <div class="bank-bar" role="img" aria-label="New messages by bank">
            ${banks
              .filter((bank) => bank.newCount > 0)
              .map(
                (bank) =>
                  html`<span style="width:${(bank.newCount / Math.max(1, newTotal)) * 100}%;background:${bank.color}" title="${bank.bank}: ${bank.newCount}"></span>`,
              )}
          </div>
          <div class="bank-pills">
            ${banks.map(
              (bank) => html`<button
                class="chip bank-pill ${selected.has(bank.bank) ? 'selected' : ''}"
                data-action="toggle-bank"
                data-bank="${bank.bank}"
                aria-pressed="${selected.has(bank.bank)}"
                title="${bank.messages} message${bank.messages === 1 ? '' : 's'}${bank.senders.length ? ` from ${bank.senders.join(', ')}` : ''}"
              >
                <span class="legend-dot" style="background:${bank.color}"></span>
                <span>${bank.bank}</span>
                <span class="badge">${bank.newCount}</span>
              </button>`,
            )}
          </div>
          <div class="t-body-sm" style="margin-top:8px">
            ${summary.found} transactions found · ${summary.already} already in your ledger ·
            ${summary.fresh} new · ${summary.notTransactions} not transactions
          </div>
        </div>`
      : ''}

    <form data-form="sms-import" style="margin-top:12px">
      ${selectedBanks.length
        ? selectedBanks.map(bankSection)
        : emptyState({
            glyph: 'chat',
            title: 'Nothing selected to import',
            body: banks.length
              ? 'Pick at least one bank above to see what it contains.'
              : 'None of these messages looked like bank transactions.',
          })}
      <div class="row" style="margin-top:12px;gap:8px">
        <button class="btn btn-text" type="button" data-action="reset-sms">Cancel</button>
        <span class="grow"></span>
        <button class="btn btn-filled" type="submit" ${chosen.length || backfill.length ? '' : raw('disabled')}>
          ${importLabel || 'Import 0 transactions'}
        </button>
      </div>
    </form>
  `;
}

/**
 * Parses SMS text into a preview: drafts, per-bank counts and the default
 * selection (every bank). Duplicates of rows already in [existingTransactions]
 * are marked so they don't inflate the counts.
 */
export function buildSmsPreview(text, fileName, defaultCurrency, existingTransactions = []) {
  const messages = parseSmsMessages(text);
  if (!messages.length) return null;
  const { drafts, skipped, total, banks, skippedByBank } = smsMessagesToTransactions(messages, {
    defaultCurrency,
  });
  // The same matcher the import uses, so the preview flags exactly what will
  // happen: an exact repeat, or an SMS row the ledger already has under a
  // slightly different timestamp/merchant text.
  const matcher = createTransactionMatcher(existingTransactions);
  for (const draft of drafts) {
    const match = matcher.match(draft);
    draft.duplicate = Boolean(match);
    // A duplicate still has value when the stored row has no message yet:
    // importing it attaches the original SMS.
    draft.canBackfill = Boolean(match && draft.smsBody && !match.row.smsBody);
    if (match) matcher.consume(match.row);
  }
  const newByBank = new Map();
  for (const draft of drafts) {
    if (!draft.duplicate) newByBank.set(draft.bank, (newByBank.get(draft.bank) ?? 0) + 1);
  }
  // A bank whose messages produced no transactions is noise (OTP-only
  // senders). The catch-all stays, so its skipped messages can be inspected.
  const visible = banks.filter((bank) => bank.drafts > 0 || bank.bank === POSSIBLY_NON_BANKING);
  const bankRows = visible.map((bank, index) => ({
    ...bank,
    newCount: newByBank.get(bank.bank) ?? 0,
    color: BANK_COLORS[index % BANK_COLORS.length],
  }));
  return {
    fileName,
    drafts,
    skipped,
    total,
    banks: bankRows,
    skippedByBank,
    selected: new Set(bankRows.map((bank) => bank.bank)),
  };
}

function setPendingSms(text, fileName, defaultCurrency, existingTransactions = []) {
  pendingSms = buildSmsPreview(text, fileName, defaultCurrency, existingTransactions);
  return pendingSms ? pendingSms.drafts.filter((draft) => !draft.duplicate).length : 0;
}

/** Wires a drop zone to a hidden file input (both optional). */
function wireDropZone(selector, inputSelector, onFile) {
  const zone = document.querySelector(selector);
  if (!zone) return;
  const open = () => document.querySelector(inputSelector)?.click();
  zone.addEventListener('click', open);
  zone.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      open();
    }
  });
  zone.addEventListener('dragover', (event) => {
    event.preventDefault();
    zone.classList.add('dragging');
  });
  zone.addEventListener('dragleave', () => zone.classList.remove('dragging'));
  zone.addEventListener('drop', async (event) => {
    event.preventDefault();
    zone.classList.remove('dragging');
    const file = event.dataTransfer?.files?.[0];
    if (file) await onFile(file);
  });
}
