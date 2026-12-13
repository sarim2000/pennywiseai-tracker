/**
 * Persistence adapters. The app is local-first: by default everything lives in
 * this browser's localStorage (no server, no account). Tests use the memory
 * adapter; a future IndexedDB adapter can implement the same interface.
 */

import { STORAGE_KEY } from './models.js';

/**
 * @typedef {{ load: () => object|null, save: (state: object) => void, clear: () => void }} StorageAdapter
 */

/** @returns {StorageAdapter} */
export function localStorageAdapter(storage = globalThis.localStorage, key = STORAGE_KEY) {
  const available = Boolean(storage);
  return {
    load() {
      if (!available) return null;
      try {
        const raw = storage.getItem(key);
        return raw ? JSON.parse(raw) : null;
      } catch {
        return null;
      }
    },
    save(state) {
      if (!available) return;
      try {
        storage.setItem(key, JSON.stringify(state));
      } catch (error) {
        // Quota or private mode: keep the session usable, report once.
        console.warn('PennyWise: could not save locally.', error);
      }
    },
    clear() {
      if (!available) return;
      try {
        storage.removeItem(key);
      } catch {
        /* ignore */
      }
    },
  };
}

/** @returns {StorageAdapter} */
export function memoryAdapter(initial = null) {
  let data = initial;
  return {
    load: () => data,
    save: (state) => {
      data = JSON.parse(JSON.stringify(state));
    },
    clear: () => {
      data = null;
    },
  };
}
