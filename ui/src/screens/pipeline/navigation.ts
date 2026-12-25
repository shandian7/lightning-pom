// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Route and scroll bookmarks for the pipelines screens: the list keeps its filter/page in the fragment,
 * and opening a definition leaves a one-shot bookmark so going back restores both scroll position and focus.
 */

const RETURN_CONTEXT_KEY = 'lp-pipelines-return-context';

export type ReturnContext = {
  prefix: string;
  id: string;
  scrollTop: number;
};

export function rememberReturnContext(prefix: string, id: string): void {
  try {
    sessionStorage.setItem(
      RETURN_CONTEXT_KEY,
      JSON.stringify({
        prefix,
        id,
        scrollTop:
          document.querySelector<HTMLElement>('.lp-page')?.scrollTop ??
          document.querySelector<HTMLElement>('.lp-content')?.scrollTop ??
          0,
      } satisfies ReturnContext),
    );
  } catch {
    // A private-mode tab cannot use sessionStorage; the route context is still preserved.
  }
}

export function readReturnContext(): ReturnContext | null {
  try {
    const raw = sessionStorage.getItem(RETURN_CONTEXT_KEY);
    if (raw === null) return null;
    const parsed = JSON.parse(raw) as Partial<ReturnContext>;
    if (
      typeof parsed.prefix !== 'string' ||
      typeof parsed.id !== 'string' ||
      typeof parsed.scrollTop !== 'number'
    ) {
      sessionStorage.removeItem(RETURN_CONTEXT_KEY);
      return null;
    }
    return parsed as ReturnContext;
  } catch {
    return null;
  }
}

export function clearReturnContext(): void {
  try {
    sessionStorage.removeItem(RETURN_CONTEXT_KEY);
  } catch {
    // Storage can be unavailable; focus restoration simply has no bookmark to consume.
  }
}

export function positiveSegment(value: string | undefined, fallback: number): number {
  const parsed = Number(value);
  return Number.isInteger(parsed) && parsed > 0 ? parsed : fallback;
}

export function encodeListName(name: string): string {
  return name.length === 0 ? '_' : encodeURIComponent(name);
}

export function decodeListName(value: string | undefined): string {
  return value === undefined || value === '_' ? '' : decodeURIComponent(value);
}
