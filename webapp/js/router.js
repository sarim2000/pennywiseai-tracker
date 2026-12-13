/** Hash router: #/home, #/transactions?type=EXPENSE, #/settings/categories, ... */

export function parseHash(hash = globalThis.location?.hash ?? '') {
  const raw = String(hash || '').replace(/^#\/?/, '');
  const [pathPart, queryPart] = raw.split('?');
  const path = pathPart.split('/').filter(Boolean);
  return {
    path: path.length ? path : ['home'],
    query: new URLSearchParams(queryPart || ''),
    raw,
  };
}

export function toHash(to) {
  const path = String(to || 'home');
  return path.startsWith('#') ? path : `#/${path.replace(/^\/+/, '')}`;
}

export function navigate(to) {
  const next = toHash(to);
  if (globalThis.location.hash === next) {
    globalThis.dispatchEvent(new HashChangeEvent('hashchange'));
    return;
  }
  globalThis.location.hash = next;
}

export function replace(to) {
  const next = toHash(to);
  globalThis.history.replaceState(null, '', next);
  globalThis.dispatchEvent(new HashChangeEvent('hashchange'));
}

export function back(fallback = 'home') {
  if (globalThis.history.length > 1) globalThis.history.back();
  else navigate(fallback);
}

export function buildQuery(params = {}) {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value === undefined || value === null || value === '') continue;
    query.set(key, String(value));
  }
  const text = query.toString();
  return text ? `?${text}` : '';
}
