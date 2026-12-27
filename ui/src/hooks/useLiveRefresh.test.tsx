// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  LIVE_POLL_MILLIS,
  LIVE_STALE_AFTER_MILLIS,
  ReadStamp,
  useLiveRefresh,
} from './useLiveRefresh';

/**
 * The reads on these screens are pulled, not pushed. These cases hold the two cheap ways the console makes a
 * pulled reading follow the operator - coming back to the window or tab, and watching work that is still in
 * flight - and the one thing it deliberately does not do: poll a settled screen or a hidden tab.
 */

function Harness(props: {
  read: () => Promise<boolean>;
  active?: boolean;
  pollRead?: () => Promise<boolean>;
  pollMillis?: number;
  subject?: string | null;
}) {
  const live = useLiveRefresh(props.read, {
    ...(props.active === undefined ? {} : { active: props.active }),
    ...(props.pollRead === undefined ? {} : { pollRead: props.pollRead }),
    ...(props.pollMillis === undefined ? {} : { pollMillis: props.pollMillis }),
    ...(props.subject === undefined ? {} : { subject: props.subject }),
  });
  return (
    <div>
      <span data-testid="at">{live.lastReadAt === null ? '' : live.lastReadAt.toISOString()}</span>
      <span data-testid="stale">{live.stale ? 'stale' : 'fresh'}</span>
      <button type="button" onClick={() => void live.refresh()}>
        manual
      </button>
    </div>
  );
}

let visibility: DocumentVisibilityState;

beforeEach(() => {
  vi.useFakeTimers();
  visibility = 'visible';
  Object.defineProperty(document, 'visibilityState', {
    configurable: true,
    get: () => visibility,
  });
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  Reflect.deleteProperty(document, 'visibilityState');
});

async function flush() {
  await act(async () => {
    await Promise.resolve();
  });
}

async function focus() {
  await act(async () => {
    window.dispatchEvent(new Event('focus'));
  });
}

async function show(next: DocumentVisibilityState) {
  visibility = next;
  await act(async () => {
    document.dispatchEvent(new Event('visibilitychange'));
  });
}

async function advance(ms: number) {
  await act(async () => {
    vi.advanceTimersByTime(ms);
  });
}

describe('a reading that follows the operator', () => {
  it('is read once on mount and again when the window regains focus', async () => {
    const read = vi.fn(async () => true);
    render(<Harness read={read} />);
    await flush();

    expect(read).toHaveBeenCalledTimes(1);
    expect(screen.getByTestId('at').textContent).not.toBe('');

    await focus();

    expect(read).toHaveBeenCalledTimes(2);
  });

  it('is read again when the tab becomes visible, and not when it is hidden', async () => {
    const read = vi.fn(async () => true);
    render(<Harness read={read} />);
    await flush();

    await show('hidden');
    expect(read).toHaveBeenCalledTimes(1);

    await show('visible');
    expect(read).toHaveBeenCalledTimes(2);
  });

  it('is polled only while the screen has work in flight', async () => {
    const read = vi.fn(async () => true);
    const { rerender } = render(<Harness read={read} />);
    await flush();

    expect(read).toHaveBeenCalledTimes(1);
    await advance(LIVE_POLL_MILLIS * 3);
    expect(read).toHaveBeenCalledTimes(1);

    rerender(<Harness read={read} active />);
    await advance(LIVE_POLL_MILLIS);
    expect(read).toHaveBeenCalledTimes(2);
    // One interval at a time: two ticks inside the same synchronous jump would land while the first read is
    // still in flight, and the single-flight guard is what the next case holds on purpose.
    await advance(LIVE_POLL_MILLIS);
    await advance(LIVE_POLL_MILLIS);
    expect(read).toHaveBeenCalledTimes(4);

    rerender(<Harness read={read} />);
    await advance(LIVE_POLL_MILLIS * 2);
    expect(read).toHaveBeenCalledTimes(4);
  });

  it('is not polled while the tab is hidden, even with work in flight', async () => {
    visibility = 'hidden';
    const read = vi.fn(async () => true);
    render(<Harness read={read} active />);
    await flush();

    // The first read is what a mount must do; the polling is what a hidden tab must not do.
    expect(read).toHaveBeenCalledTimes(1);
    await advance(LIVE_POLL_MILLIS * 3);
    expect(read).toHaveBeenCalledTimes(1);

    await show('visible');
    expect(read).toHaveBeenCalledTimes(2);
    await advance(LIVE_POLL_MILLIS);
    expect(read).toHaveBeenCalledTimes(3);
  });

  it('uses the lightweight read only for interval ticks', async () => {
    const read = vi.fn(async () => true);
    const pollRead = vi.fn(async () => true);
    const { rerender } = render(
      <Harness read={read} pollRead={pollRead} pollMillis={1_000} active subject="one" />,
    );
    await flush();

    expect(read).toHaveBeenCalledTimes(1);
    expect(pollRead).not.toHaveBeenCalled();

    await advance(1_000);
    expect(pollRead).toHaveBeenCalledTimes(1);
    expect(read).toHaveBeenCalledTimes(1);

    await act(async () => {
      screen.getByRole('button', { name: 'manual' }).click();
    });
    expect(read).toHaveBeenCalledTimes(2);
    expect(pollRead).toHaveBeenCalledTimes(1);

    await focus();
    expect(read).toHaveBeenCalledTimes(3);

    rerender(<Harness read={read} pollRead={pollRead} pollMillis={1_000} active subject="two" />);
    await flush();
    expect(read).toHaveBeenCalledTimes(4);
    expect(pollRead).toHaveBeenCalledTimes(1);
  });

  it('lets a full refresh supersede a poll and ignores poll ticks during a full read', async () => {
    let finishPoll: ((ok: boolean) => void) | null = null;
    let finishFull: ((ok: boolean) => void) | null = null;
    const read = vi.fn(
      () =>
        new Promise<boolean>((resolve) => {
          finishFull = resolve;
        }),
    );
    const pollRead = vi.fn(
      () =>
        new Promise<boolean>((resolve) => {
          finishPoll = resolve;
        }),
    );
    const { unmount } = render(
      <Harness read={read} pollRead={pollRead} pollMillis={1_000} active />,
    );
    expect(read).toHaveBeenCalledTimes(1);

    await act(async () => {
      finishFull?.(true);
      await Promise.resolve();
    });
    await advance(1_000);
    expect(pollRead).toHaveBeenCalledTimes(1);
    expect(read).toHaveBeenCalledTimes(1);

    await act(async () => {
      screen.getByRole('button', { name: 'manual' }).click();
    });
    expect(read).toHaveBeenCalledTimes(1);

    await act(async () => {
      finishPoll?.(true);
      await Promise.resolve();
    });
    expect(read).toHaveBeenCalledTimes(2);

    await advance(1_000);
    expect(pollRead).toHaveBeenCalledTimes(1);

    await act(async () => {
      finishFull?.(true);
      await Promise.resolve();
    });
    unmount();
    expect(vi.getTimerCount()).toBe(0);
  });

  it('marks a reading possibly stale when nothing has been read for a while, and clears it on the next read', async () => {
    const read = vi.fn(async () => true);
    render(<Harness read={read} />);
    await flush();

    expect(screen.getByTestId('stale').textContent).toBe('fresh');
    await advance(LIVE_STALE_AFTER_MILLIS - 1);
    expect(screen.getByTestId('stale').textContent).toBe('fresh');
    await advance(1);
    expect(screen.getByTestId('stale').textContent).toBe('stale');

    await act(async () => {
      screen.getByRole('button', { name: 'manual' }).click();
    });

    expect(screen.getByTestId('stale').textContent).toBe('fresh');
  });

  it('queues one more pass behind a read in flight instead of dropping the caller', async () => {
    let finish: ((ok: boolean) => void) | null = null;
    const read = vi.fn(
      () =>
        new Promise<boolean>((resolve) => {
          finish = resolve;
        }),
    );
    render(<Harness read={read} />);

    expect(read).toHaveBeenCalledTimes(1);
    // A caller that just wrote something on the server asks for a reading newer than that write. The pass in
    // flight started before it, so dropping the call would leave the new work off screen until a manual click.
    await act(async () => {
      screen.getByRole('button', { name: 'manual' }).click();
    });
    expect(read).toHaveBeenCalledTimes(1);

    await act(async () => {
      finish?.(true);
      await Promise.resolve();
    });
    expect(read).toHaveBeenCalledTimes(2);
    expect(screen.getByTestId('at').textContent).not.toBe('');

    // The queued pass is itself in flight now, so settle it before asking for a third.
    await act(async () => {
      finish?.(true);
      await Promise.resolve();
    });
    await act(async () => {
      screen.getByRole('button', { name: 'manual' }).click();
    });
    expect(read).toHaveBeenCalledTimes(3);
  });

  it('does not stamp a failed read as fresh, so the stale warning can still appear', async () => {
    const read = vi.fn(async () => true);
    render(<Harness read={read} />);
    await flush();
    const first = screen.getByTestId('at').textContent;
    expect(first).not.toBe('');

    read.mockImplementation(async () => false);
    await act(async () => {
      screen.getByRole('button', { name: 'manual' }).click();
    });

    expect(screen.getByTestId('at').textContent).toBe(first);
    await advance(LIVE_STALE_AFTER_MILLIS);
    expect(screen.getByTestId('stale').textContent).toBe('stale');
  });

  it('leaves no timer behind when the screen unmounts mid-read', async () => {
    let finish: ((ok: boolean) => void) | null = null;
    const read = vi.fn(
      () =>
        new Promise<boolean>((resolve) => {
          finish = resolve;
        }),
    );
    const { unmount } = render(<Harness read={read} />);
    expect(read).toHaveBeenCalledTimes(1);

    unmount();
    await act(async () => {
      finish?.(true);
      await Promise.resolve();
    });

    expect(vi.getTimerCount()).toBe(0);
    await advance(LIVE_STALE_AFTER_MILLIS * 2);
    expect(vi.getTimerCount()).toBe(0);
  });
});

describe('the stamp beside the refresh button', () => {
  it('prints when the reading was taken, and says so when it may be old', () => {
    const at = new Date('2026-11-10T12:00:00.000Z');
    const { rerender } = render(<ReadStamp lastReadAt={at} stale={false} />);

    expect(screen.getByText(/数据截至/)).toBeTruthy();

    rerender(<ReadStamp lastReadAt={at} stale />);

    expect(screen.getByText(/可能已旧/)).toBeTruthy();
  });
});
