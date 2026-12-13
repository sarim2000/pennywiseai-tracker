/**
 * Small UI toolkit: an escaping template, shared components, and the overlay
 * (bottom sheet / dialog) + snackbar managers. Screens return markup from
 * these helpers; main.js owns event delegation.
 */

import { icon, mascot } from './icons.js';
import { formatMinor } from './money.js';
import { txSign, txTypeClass } from './models.js';

// -------------------------------------------------------------- safe markup

export class SafeHTML {
  constructor(value) {
    this.value = value;
  }

  toString() {
    return this.value;
  }
}

export function esc(value) {
  return String(value ?? '')
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
    .replaceAll("'", '&#39;');
}

function renderValue(value) {
  if (value == null || value === false) return '';
  if (value instanceof SafeHTML) return value.value;
  if (Array.isArray(value)) return value.map(renderValue).join('');
  return esc(value);
}

/** Tagged template that escapes every interpolation unless it is SafeHTML. */
export function html(strings, ...values) {
  let out = strings[0];
  for (let i = 0; i < values.length; i++) out += renderValue(values[i]) + strings[i + 1];
  return new SafeHTML(out);
}

export function raw(value) {
  return value instanceof SafeHTML ? value : new SafeHTML(String(value ?? ''));
}

// --------------------------------------------------------------- components

export function iconButton(name, { action = '', label = '', className = '', attrs = '' } = {}) {
  return html`<button type="button" class="icon-btn ${className}" data-action="${action}" aria-label="${label}" title="${label}" ${raw(attrs)}>${raw(icon(name))}</button>`;
}

export function button({
  label,
  variant = 'filled',
  action = '',
  iconName = '',
  attrs = '',
  type = 'button',
  className = '',
} = {}) {
  return html`<button type="${type}" class="btn btn-${variant} ${className}" data-action="${action}" ${raw(attrs)}>${iconName ? raw(icon(iconName, { size: 18 })) : ''}${label}</button>`;
}

export function chip({ label, selected = false, action = '', value = '', className = '' } = {}) {
  return html`<button type="button" class="chip ${selected ? 'selected' : ''} ${className}" data-action="${action}" data-value="${value}">${label}</button>`;
}

export function sectionHeader(title, action = '') {
  return html`<div class="section-header"><h2>${title}</h2>${action}</div>`;
}

export function avatar(content, { className = '', style = '' } = {}) {
  return html`<span class="avatar ${className}" ${raw(style ? `style="${style}"` : '')}>${content}</span>`;
}

export function progressBar(pct, { className = '' } = {}) {
  const clamped = Math.max(0, Math.min(100, Number(pct) || 0));
  return html`<div class="progress ${className}" role="progressbar" aria-valuenow="${clamped}" aria-valuemin="0" aria-valuemax="100"><span style="width:${clamped}%"></span></div>`;
}

export function money(minor, code, { masked = false, sign = '', className = '' } = {}) {
  return html`<span class="tabular ${className}">${formatMinor(minor, code, { masked, signPrefix: sign })}</span>`;
}

export function txAmount(tx, { masked = false } = {}) {
  const text = formatMinor(tx.amountMinor, tx.currency, { masked, signPrefix: txSign(tx.type) });
  return html`<span class="tabular amount-${txTypeClass(tx.type)}">${text}</span>`;
}

export function emptyState({ glyph = 'sparkles', title, body = '', actions = '' }) {
  const drawn = /^[a-z-]+$/.test(glyph) ? icon(glyph, { size: 30 }) : html`<span style="font-size:28px">${glyph}</span>`;
  return html`<div class="empty-state">
    <div class="empty-glyph">${raw(drawn)}</div>
    <h3>${title}</h3>
    ${body ? html`<p>${body}</p>` : ''}
    ${actions ? html`<div class="empty-actions">${raw(actions)}</div>` : ''}
  </div>`;
}

export function field({ label, control, hint = '' }) {
  return html`<div class="field">
    ${label ? html`<label>${label}</label>` : ''}
    ${raw(control)}
    ${hint ? html`<span class="t-label-sm">${hint}</span>` : ''}
  </div>`;
}

export function textInput({ name, value = '', placeholder = '', type = 'text', attrs = '' } = {}) {
  return html`<input class="input" type="${type}" name="${name}" value="${value}" placeholder="${placeholder}" ${raw(attrs)} />`;
}

export function select({ name, options, value = '', attrs = '' } = {}) {
  return html`<select class="select" name="${name}" ${raw(attrs)}>
    ${options.map(
      (option) =>
        html`<option value="${option.value}" ${option.value === value ? raw('selected') : ''}>${option.label}</option>`,
    )}
  </select>`;
}

export function mascotMarkup(size = 52, mood = 'calm') {
  return raw(mascot({ size, mood }));
}

export function txAvatar(state, tx, { className = '' } = {}) {
  const emoji = categoryEmojiFor(state, tx.category);
  return avatar(emoji, { className: `avatar-${txTypeClass(tx.type)} ${className}` });
}

function categoryEmojiFor(state, name) {
  if (name === 'Transfer') return '⇄';
  if (name === 'Investments') return '📈';
  return state.categories.find((c) => c.name === name)?.emoji ?? '📦';
}

/**
 * The bank message behind a transaction, when it has one (imported from SMS
 * or a phone backup). Hidden while the user hides amounts: the message
 * carries figures that can't be masked.
 */
export function originalSmsCard(tx, { masked = false } = {}) {
  if (!tx?.smsBody) return '';
  return html`<div class="card tight" style="margin-top:12px">
    <div class="row between" style="padding:2px 4px 8px">
      <span class="row" style="gap:8px">
        ${raw(icon('chat', { size: 18 }))}
        <span class="t-title-md">Original SMS</span>
      </span>
      <span class="badge">${tx.smsSender || 'Bank'}</span>
    </div>
    ${masked
      ? html`<p class="t-body-sm">Hidden while amounts are hidden.</p>`
      : html`<p class="t-body-md" style="white-space:pre-wrap;overflow-wrap:anywhere;color:var(--on-surface-variant)">${tx.smsBody}</p>`}
  </div>`;
}

// ------------------------------------------------------------------ overlays

let overlay = null;

function overlayRoot() {
  return document.getElementById('overlay-root');
}

/**
 * @param {{
 *   kind?: 'sheet'|'dialog', title?: string, body?: SafeHTML|string,
 *   actions?: {label: string, action: string, variant?: string, submit?: boolean}[],
 *   formId?: string, onAction?: (action: string) => void,
 *   onSubmit?: (form: HTMLFormElement) => void, dismissible?: boolean
 * }} config
 */
export function openOverlay(config) {
  overlay = { kind: 'sheet', dismissible: true, actions: [], ...config };
  renderOverlay();
}

export function openSheet(config) {
  openOverlay({ ...config, kind: 'sheet' });
}

export function openDialog(config) {
  openOverlay({ ...config, kind: 'dialog' });
}

export function closeOverlay() {
  overlay = null;
  const root = overlayRoot();
  if (root) root.innerHTML = '';
}

export function hasOverlay() {
  return Boolean(overlay);
}

export function overlayDismissible() {
  return overlay?.dismissible !== false;
}

export function overlayHandle(action, element = null) {
  overlay?.onAction?.(action, element);
}

export function overlaySubmit(form) {
  overlay?.onSubmit?.(form);
}

function renderOverlay() {
  const root = overlayRoot();
  if (!root || !overlay) return;
  const actions = (overlay.actions || [])
    .map(
      (action) =>
        html`<button type="${action.submit ? 'submit' : 'button'}" class="btn btn-${action.variant || 'text'}" data-overlay-action="${action.action || 'close'}">${action.label}</button>`,
    )
    .join('');
  const content = html`
    <div class="overlay-backdrop" data-overlay-close></div>
    <div class="overlay-host">
      <div class="${overlay.kind === 'dialog' ? 'dialog' : 'sheet'}" role="dialog" aria-modal="true" aria-label="${overlay.title || 'Dialog'}">
        ${overlay.kind === 'sheet' ? html`<div class="sheet-handle"></div>` : ''}
        ${overlay.title
          ? html`<div class="sheet-head"><h2>${overlay.title}</h2>
              <button type="button" class="icon-btn" data-overlay-close aria-label="Close">${raw(icon('close'))}</button>
            </div>`
          : ''}
        ${overlay.formId
          ? html`<form id="overlay-form" data-overlay-form="${overlay.formId}">
              ${raw(overlay.body ?? '')}
              ${actions ? html`<div class="sheet-actions">${raw(actions)}</div>` : ''}
            </form>`
          : html`${raw(overlay.body ?? '')}${actions ? html`<div class="sheet-actions">${raw(actions)}</div>` : ''}`}
      </div>
    </div>`;
  root.innerHTML = content.toString();
  const focusTarget = root.querySelector('input, select, textarea, button.btn');
  if (focusTarget) setTimeout(() => focusTarget.focus(), 30);
}

export function openMenu({ title = '', items = [] }) {
  const body = html`<div class="menu-sheet">
    ${items.map(
      (item) =>
        html`<button type="button" class="menu-item ${item.danger ? 'danger' : ''}" data-overlay-action="${item.action}">
          ${item.icon ? raw(icon(item.icon, { size: 20 })) : ''}${item.label}
        </button>`,
    )}
  </div>`;
  openSheet({ title, body });
}

export function confirmDialog({ title, message, confirmLabel = 'Delete', danger = true, onConfirm }) {
  openDialog({
    title,
    body: html`<p>${message}</p>`,
    actions: [
      { label: 'Cancel', action: 'cancel', variant: 'text' },
      { label: confirmLabel, action: 'confirm', variant: danger ? 'danger' : 'filled' },
    ],
    onAction: (action) => {
      closeOverlay();
      if (action === 'confirm') onConfirm?.();
    },
  });
}

// ------------------------------------------------------------------ snackbar

let snackbarTimer = null;

export function toast(message, { actionLabel = '', onAction = null, duration = 3500 } = {}) {
  const root = document.getElementById('snackbar-root');
  if (!root) return;
  clearTimeout(snackbarTimer);
  root.innerHTML = html`<div class="snackbar" role="status">
    <span>${message}</span>
    ${actionLabel ? html`<button type="button" data-snackbar-action>${actionLabel}</button>` : ''}
  </div>`.toString();
  if (actionLabel && onAction) {
    root.querySelector('[data-snackbar-action]')?.addEventListener(
      'click',
      () => {
        root.innerHTML = '';
        onAction();
      },
      { once: true },
    );
  }
  snackbarTimer = setTimeout(() => {
    root.innerHTML = '';
  }, duration);
}

export function dismissToast() {
  clearTimeout(snackbarTimer);
  const root = document.getElementById('snackbar-root');
  if (root) root.innerHTML = '';
}
