// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useSyncExternalStore } from 'react';
import { readStoredValue, writeStoredValue } from '../utils/storage';
import { zh, type MessageKey } from './catalog';

export type { MessageKey };

export type Locale = 'zh' | 'en';

export type MessageParams = Record<string, string | number>;

/**
 * A sentence either arrives from somewhere else - the contract's `error`, the browser's own rejection reason, a
 * value off the wire - and is shown exactly as it came, or it is ours and lives in the catalog. Keeping the two
 * apart is what lets an alert already on screen change language with the rest of the console: a Failure carries
 * a key, not a sentence resolved at the moment the request failed.
 */
export type Sentence =
  { readonly text: string } | { readonly key: MessageKey; readonly params?: MessageParams };

const STORAGE_KEY = 'lightningpom:v1:locale';
const LEGACY_STORAGE_KEY = 'lightningpom-locale';
const PSEUDO_STORAGE_KEY = 'lightningpom:v1:pseudo';
const LEGACY_PSEUDO_STORAGE_KEY = 'lightningpom-pseudo';

/** Also the Intl tag: a date rendered in Chinese carries 年/月/日, which is Chinese text on an English screen. */
const TAGS: Record<Locale, string> = { zh: 'zh-CN', en: 'en' };

function readStored(): Locale {
  const stored = readStoredValue(STORAGE_KEY, LEGACY_STORAGE_KEY);
  return stored === 'en' ? 'en' : 'zh';
}

/**
 * Pseudo-localisation is a layout lens, not a language. It is switched on by `?pseudo=1` in the URL
 * or by its own localStorage key, never by the header's language switch: an operator would have no
 * reason to choose it, while a test that wants long labels can. It reads the same catalog the real
 * languages do, so what it stretches is exactly what production would show.
 */
function readStoredPseudo(): boolean {
  if (new URLSearchParams(window.location.search).get('pseudo') === '1') {
    return true;
  }
  return readStoredValue(PSEUDO_STORAGE_KEY, LEGACY_PSEUDO_STORAGE_KEY) === '1';
}

let current: Locale = readStored();
let pseudo = readStoredPseudo();
let snapshot: { locale: Locale; pseudo: boolean } = { locale: current, pseudo };
const listeners = new Set<() => void>();

export function localeTag(): string {
  return TAGS[current];
}

/**
 * Stretch a resolved sentence by a third of its own length, so a label that only fits the Chinese
 * text wraps or overflows here instead of in production. Parameters and markdown links survive intact:
 * `{name}` is already replaced by the time this runs, and a link's URL is not text at all. A parameter
 * whose own value contains brackets or braces is the one case this mangles - acceptable for a test lens.
 */
export function pseudoText(value: string): string {
  const tokens = /\[[^\]]*\]\([^)]*\)|\{[^}]*\}/g;
  let out = '';
  let cursor = 0;
  for (const match of value.matchAll(tokens)) {
    const index = match.index ?? 0;
    out += stretch(value.slice(cursor, index));
    const token = match[0];
    const link = /^\[([^\]]*)\]\(([^)]*)\)$/.exec(token);
    out += link === null ? token : `[${stretch(link[1] ?? '')}](${link[2] ?? ''})`;
    cursor = index + token.length;
  }
  return out + stretch(value.slice(cursor));
}

function stretch(text: string): string {
  return text.length === 0 ? text : text + text.slice(0, Math.ceil(text.length / 3));
}

/**
 * A missing key falls back to the Chinese sentence, and if that is missing too, to the key name: an operator
 * can read a sentence in the wrong language, but a bare `undefined` in the UI tells them nothing at all. The
 * English catalog is typed against the Chinese keys, so the second fallback is a runtime safety net rather
 * than the way a gap is normally found.
 */
export function t(key: MessageKey, params?: MessageParams): string {
  // A key missing from both catalogs resolves to its own name rather than `undefined`: the return type is a
  // sentence, and a caller that interpolates must never throw on a gap the type system could not see.
  const message = (current === 'en' ? english?.[key] : undefined) ?? zh[key] ?? key;
  const resolved =
    params === undefined
      ? message
      : message.replace(/\{(\w+)\}/g, (whole, name: string) =>
          Object.hasOwn(params, name) ? String(params[name]) : whole,
        );
  return pseudo ? pseudoText(resolved) : resolved;
}

export function resolve(sentence: Sentence): string {
  return 'text' in sentence ? sentence.text : t(sentence.key, sentence.params);
}

function writeToDocument(): void {
  document.documentElement.lang = TAGS[current];
  document.title = t('app.title');
}

let english: Record<MessageKey, string> | null = null;
let englishLoading: Promise<void> | null = null;

/**
 * Fetches the English catalog on demand. Only one import is in flight at a time; until it resolves,
 * `t` serves Chinese for English keys, and any screen already on English re-renders when it lands.
 */
export function ensureEnglishCatalog(): Promise<void> {
  if (english !== null) {
    return Promise.resolve();
  }
  englishLoading ??= import('./catalog-en')
    .then((catalog) => {
      english = catalog.en;
    })
    .finally(() => {
      englishLoading = null;
    });
  return englishLoading;
}

/** Entry-point helper: an operator whose saved locale is English must not get one Chinese first paint. */
export async function preloadInitialLocale(): Promise<void> {
  if (current === 'en') {
    await ensureEnglishCatalog();
  }
}

export function setLocale(next: Locale): void {
  if (next === current) {
    return;
  }
  current = next;
  writeStoredValue(STORAGE_KEY, next);
  if (next === 'en' && english === null) {
    void ensureEnglishCatalog().then(() => {
      if (current === 'en') {
        writeToDocument();
        publish();
      }
    });
  }
  writeToDocument();
  publish();
}

export function setPseudo(next: boolean): void {
  if (next === pseudo) {
    return;
  }
  pseudo = next;
  writeStoredValue(PSEUDO_STORAGE_KEY, next ? '1' : '0');
  writeToDocument();
  publish();
}

function publish(): void {
  snapshot = { locale: current, pseudo };
  listeners.forEach((listener) => {
    listener();
  });
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

/**
 * The operator's choice, remembered the same way the theme is: one key in localStorage, read once at load.
 * Nothing is sent to the control plane - `Principal` has no locale field and the contract has no locale header,
 * so this is a front-end preference and says so.
 */
export function useUiLocale(): {
  locale: Locale;
  setLocale: (next: Locale) => void;
  pseudo: boolean;
  setPseudo: (next: boolean) => void;
} {
  const state = useSyncExternalStore(subscribe, () => snapshot);
  return { ...state, setLocale, setPseudo };
}

writeToDocument();
