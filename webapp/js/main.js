/** PennyWise Web bootstrap: store, theme, shell, routing and event delegation. */

import { localStorageAdapter } from './storage.js';
import { createStore } from './store.js';
import { parseHash, navigate, replace, back } from './router.js';
import {
  closeOverlay,
  confirmDialog,
  hasOverlay,
  html,
  iconButton,
  overlayDismissible,
  overlayHandle,
  overlaySubmit,
  openDialog,
  openSheet,
  raw,
  toast,
} from './ui.js';
import { icon } from './icons.js';

import homeScreen from './screens/home.js';
import transactionsScreen from './screens/transactions.js';
import addScreen from './screens/add.js';
import detailScreen from './screens/detail.js';
import planScreen from './screens/plan.js';
import analyticsScreen from './screens/analytics.js';
import settingsScreen from './screens/settings.js';
import importScreen from './screens/import.js';

const ROUTES = {
  home: homeScreen,
  transactions: transactionsScreen,
  transaction: detailScreen,
  add: addScreen,
  edit: addScreen,
  plan: planScreen,
  analytics: analyticsScreen,
  settings: settingsScreen,
  import: importScreen,
};

const NAV_ITEMS = [
  { key: 'home', label: 'Home', icon: 'home' },
  { key: 'transactions', label: 'Transactions', icon: 'receipt' },
  { key: 'plan', label: 'Plan', icon: 'wallet' },
  { key: 'analytics', label: 'Insights', icon: 'analytics' },
];

const SETTINGS_TITLES = {
  categories: 'Categories',
  accounts: 'Accounts',
  data: 'Data & privacy',
};

const store = createStore(localStorageAdapter());

let currentScreen = homeScreen;
let currentCtx = null;
let lastRoute = '';

const app = document.getElementById('app');
const darkQuery = globalThis.matchMedia ? globalThis.matchMedia('(prefers-color-scheme: dark)') : null;

// ------------------------------------------------------------------- theme

function applyTheme(settings) {
  const root = document.documentElement;
  const dark = settings.theme === 'dark' || (settings.theme === 'system' && darkQuery?.matches);
  root.dataset.theme = dark ? 'dark' : 'light';
  root.dataset.amoled = settings.amoled ? 'true' : 'false';
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', dark ? '#000000' : '#FAFAFA');
}

darkQuery?.addEventListener?.('change', () => applyTheme(store.getState().settings));

// ------------------------------------------------------------------- shell

function titleFor(key, screen, params) {
  if (key === 'transaction') return 'Transaction';
  if (key === 'edit') return 'Edit transaction';
  if (key === 'settings' && params[0]) return SETTINGS_TITLES[params[0]] || 'Settings';
  return screen.title;
}

function activeTabFor(key, screen) {
  if (key === 'transaction' || key === 'add' || key === 'edit' || key === 'import') return 'transactions';
  if (key === 'settings') return null;
  return screen.tab;
}

function headerMarkup(title, push, initials) {
  return html`<header class="app-header">
    ${push
      ? iconButton('arrow-back', { action: 'header-back', label: 'Back' })
      : html`<span class="row" style="gap:8px">${raw(icon('wallet', { size: 26 }))}</span>`}
    <div class="header-title">${title}</div>
    ${push
      ? ''
      : html`<button class="avatar" data-action="header-settings" aria-label="Open settings" style="background:var(--primary-container);color:var(--on-primary-container);font:var(--type-label-large)">
          ${initials}
        </button>`}
  </header>`;
}

function navMarkup(active) {
  return html`<div class="nav-dock">
    <div class="nav-dock-inner">
      <nav class="nav-pill" aria-label="Main">
        ${NAV_ITEMS.map(
          (item) => html`<button type="button" class="nav-item ${active === item.key ? 'active' : ''}" data-action="nav" data-route="${item.key}" aria-label="${item.label}" aria-current="${active === item.key ? 'page' : 'false'}">
            <span class="nav-tooltip">${item.label}</span>
            ${raw(icon(item.icon))}
          </button>`,
        )}
      </nav>
      <div class="nav-dock-actions">
        <button type="button" class="nav-add" data-action="nav-add" aria-label="Add transaction" title="Add transaction">
          ${raw(icon('plus'))}
        </button>
      </div>
    </div>
  </div>`;
}

// ------------------------------------------------------------------ render

function render() {
  const route = parseHash();
  const key = ROUTES[route.path[0]] ? route.path[0] : 'home';
  const screen = ROUTES[key];
  const params = route.path.slice(1);
  const state = store.getState();
  const title = titleFor(key, screen, params);
  const active = activeTabFor(key, screen);
  const push = screen.header === 'push';
  const initials = (state.settings.userName || 'P').trim().charAt(0).toUpperCase();

  if (route.raw !== lastRoute) {
    lastRoute = route.raw;
    closeOverlay();
  }

  applyTheme(state.settings);

  currentCtx = {
    store,
    params,
    query: route.query,
    navigate,
    replace,
    back,
    refresh: render,
    openSheet,
    openDialog,
    closeOverlay,
    toast,
    confirmDialog,
    routeKey: key,
  };
  currentScreen = screen;

  document.title = `${title} · PennyWise`;
  app.innerHTML = html`${headerMarkup(title, push, initials)}
    <main class="app-main" id="main-content">${screen.render(currentCtx)}</main>
    ${navMarkup(active)}`.toString();
  screen.mount?.(currentCtx);
}

// -------------------------------------------------------------- delegation

const GLOBAL_ACTIONS = {
  nav: (el) => navigate(el.dataset.route),
  'nav-add': () => navigate('add'),
  'header-back': () => back('home'),
  'header-settings': () => navigate('settings'),
};

document.addEventListener('click', (event) => {
  const target = event.target.closest('button, [data-overlay-close], [data-overlay-action], [data-action]');
  if (!target) return;

  if (target.hasAttribute('data-overlay-close')) {
    if (overlayDismissible()) closeOverlay();
    return;
  }
  const overlayAction = target.getAttribute('data-overlay-action');
  if (overlayAction != null) {
    overlayHandle(overlayAction, target);
    return;
  }
  const action = target.getAttribute('data-action');
  if (!action) return;
  if (GLOBAL_ACTIONS[action]) {
    GLOBAL_ACTIONS[action](target, event, currentCtx);
    return;
  }
  const handler = currentScreen.actions?.[action];
  if (handler) handler(target, event, currentCtx);
});

document.addEventListener('submit', (event) => {
  const form = event.target;
  if (!(form instanceof HTMLFormElement)) return;
  const overlayForm = form.getAttribute('data-overlay-form');
  if (overlayForm != null) {
    event.preventDefault();
    overlaySubmit(form);
    return;
  }
  const name = form.getAttribute('data-form');
  if (name != null) {
    event.preventDefault();
    currentScreen.forms?.[name]?.(form, currentCtx);
  }
});

document.addEventListener('change', (event) => {
  const el = event.target;
  if (el instanceof HTMLInputElement && el.type === 'file') {
    const fileAction = el.getAttribute('data-file-action');
    if (fileAction && el.files?.[0]) {
      currentScreen.files?.[fileAction]?.(el.files[0], el, currentCtx);
      el.value = '';
    }
    return;
  }
  // A sheet can re-render itself on a change (e.g. a rule's field picker).
  if (el.closest?.('#overlay-root') && el.hasAttribute?.('data-overlay-change')) {
    overlayHandle(el.getAttribute('data-overlay-change'), el);
    return;
  }
  const changeAction = el.closest?.('[data-change-action]')?.getAttribute('data-change-action');
  if (changeAction) currentScreen.changes?.[changeAction]?.(el, event, currentCtx);
});

document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape' && hasOverlay() && overlayDismissible()) closeOverlay();
});

globalThis.addEventListener('hashchange', render);
store.subscribe(() => render());

render();
