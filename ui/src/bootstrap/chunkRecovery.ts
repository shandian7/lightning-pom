// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Recovery for a stale chunk after a release swap (F3). Vite gives hashed asset names, so an tab the operator
 * left open across a deploy can ask for a chunk that no longer exists and load it as a bare rejection - the
 * per-screen ErrorBoundary catches the render-time throw, but the raw modulepreload / dynamic-import failure
 * escapes it and leaves a white screen with no button to press. This installs the two global listeners that
 * catch those, and reloads once so the browser fetches the current manifest.
 *
 * A reload is guarded by a session-scoped timestamp: without it a chunk that is genuinely missing (a bad build,
 * not a stale one) would reload forever, each load failing the same way. One retry per 60s window is enough to
 * recover from a deploy and impossible to turn into a loop. A successful load clears the mark, so the next
 * deploy can try again.
 */

const STORAGE_KEY = 'lightningpom.chunk-recovery.at';
/** Exposed for the loop-breaker test: the key is a storage contract, not a hidden implementation detail. */
export const STORAGE_KEY_FOR_TEST = STORAGE_KEY;
const WINDOW_MS = 60_000;

const CHUNK_MESSAGE =
  /loading (css )?chunk .+ failed|failed to fetch dynamically imported module|importing a module script failed|error loading dynamically imported module/i;

function isChunkFailure(reason: unknown): boolean {
  if (reason === null || reason === undefined) {
    return false;
  }
  const name = (reason as { name?: unknown }).name;
  if (name === 'ChunkLoadError') {
    return true;
  }
  const message = reason instanceof Error ? reason.message : String(reason);
  return CHUNK_MESSAGE.test(message);
}

function lastAttempt(): number {
  try {
    return Number(sessionStorage.getItem(STORAGE_KEY) ?? 0) || 0;
  } catch {
    return 0;
  }
}

/** Whether a retry is allowed now, writing the mark when it is so two events in one window cannot both reload. */
function claimRetry(): boolean {
  const now = Date.now();
  if (now - lastAttempt() < WINDOW_MS) {
    return false;
  }
  try {
    sessionStorage.setItem(STORAGE_KEY, String(now));
  } catch {
    // A browser that denies storage cannot be guarded; refusing the reload is safer than looping.
    return false;
  }
  return true;
}

/** Called once the app has mounted cleanly, so a later deploy starts with a fresh retry budget. */
export function clearChunkRecovery(): void {
  try {
    sessionStorage.removeItem(STORAGE_KEY);
  } catch {
    // Nothing to clear when storage is unavailable; claimRetry already refuses in that case.
  }
}

/**
 * Installs the global chunk-failure listeners. Returns the uninstall function. In dev this is a no-op: HMR
 * already recovers, and a dev-time chunk miss is a build bug that a silent reload would hide.
 */
export function installChunkRecovery(
  reload: () => void = () => window.location.reload(),
  enabled: boolean = !import.meta.env.DEV,
): () => void {
  if (!enabled) {
    return () => {};
  }
  const fail = (reason: unknown) => {
    if (isChunkFailure(reason) && claimRetry()) {
      reload();
    }
  };
  const onError = (event: ErrorEvent) => fail(event.error ?? event.message);
  const onRejection = (event: PromiseRejectionEvent) => fail(event.reason);
  window.addEventListener('error', onError, true);
  window.addEventListener('unhandledrejection', onRejection);
  return () => {
    window.removeEventListener('error', onError, true);
    window.removeEventListener('unhandledrejection', onRejection);
  };
}
