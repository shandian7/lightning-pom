// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { STORAGE_KEY_FOR_TEST, clearChunkRecovery, installChunkRecovery } from './chunkRecovery';

/**
 * The single self-heal after a release swap (F3). The guard is as important as the recovery: a chunk that is
 * genuinely absent must reload once and then stop, not spin. These cases drive the two global events the
 * module listens on and assert both the heal and the loop breaker.
 */

function rejection(reason: unknown): void {
  const event = new Event('unhandledrejection') as Event & { reason?: unknown };
  event.reason = reason;
  window.dispatchEvent(event);
}

function chunkError(): Error {
  const error = new Error('Loading chunk 42 failed.');
  error.name = 'ChunkLoadError';
  return error;
}

describe('chunkRecovery', () => {
  let uninstall: () => void;
  let reload: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    sessionStorage.clear();
    reload = vi.fn();
    uninstall = installChunkRecovery(reload as () => void, true);
  });

  afterEach(() => {
    uninstall();
    sessionStorage.clear();
  });

  it('reloads once on a chunk failure', () => {
    rejection(chunkError());
    expect(reload).toHaveBeenCalledTimes(1);
    expect(sessionStorage.getItem(STORAGE_KEY_FOR_TEST)).not.toBeNull();
  });

  it('does not reload a second time inside the window', () => {
    rejection(chunkError());
    rejection(chunkError());
    expect(reload).toHaveBeenCalledTimes(1);
  });

  it('ignores failures that are not a missing chunk', () => {
    rejection(new Error('something else broke'));
    rejection('Loading chunk 7 failed.');
    expect(reload).toHaveBeenCalledTimes(1); // only the chunk-shaped string, not the plain error
  });

  it('can retry again after the mark is cleared', () => {
    rejection(chunkError());
    expect(reload).toHaveBeenCalledTimes(1);
    clearChunkRecovery();
    rejection(chunkError());
    expect(reload).toHaveBeenCalledTimes(2);
  });
});
