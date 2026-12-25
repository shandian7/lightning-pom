// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Failure } from '../api/api';
import { backoffDelay, useReconnect } from './useReconnect';

/**
 * The console's half of an upgrade nobody notices: it waits out a platform that stopped answering, at a pace
 * that does not become a load of its own, and it stops the moment the platform answers again.
 *
 * <p>What these cases pin is not the banner - that is one assertion - but the three decisions behind it: the
 * wait starts only on "no answer" and never on a refused one, the interval doubles to a cap instead of
 * hammering a socket, and recovery has exactly one effect, which is what the shell turns into "refetch".
 */

const UNREACHABLE: Failure = {
  kind: 'unreachable',
  code: null,
  message: { key: 'failure.unreachable' },
};

const REFUSED: Failure = {
  kind: 'forbidden',
  code: 'PASSWORD_CHANGE_REQUIRED',
  message: { text: 'rotate first' },
};

function Harness(props: {
  failures: Record<string, Failure>;
  probe: () => Promise<boolean>;
  onRecovered: () => void;
}) {
  const reconnect = useReconnect({
    failures: props.failures,
    onRecovered: props.onRecovered,
    probe: props.probe,
  });
  return (
    <div>
      <span data-testid="reconnecting">{reconnect.reconnecting ? 'waiting' : 'idle'}</span>
      <span data-testid="attempt">{reconnect.attempt}</span>
    </div>
  );
}

beforeEach(() => {
  vi.useFakeTimers();
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

describe('the reconnect wait', () => {
  it('does not start on an answer that was refused, only on one that never came', async () => {
    const probe = vi.fn(async () => false);
    render(<Harness failures={{ signIn: REFUSED }} probe={probe} onRecovered={() => {}} />);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(30_000);
    });

    expect(probe).not.toHaveBeenCalled();
    expect(screen.getByTestId('reconnecting').textContent).toBe('idle');
  });

  it('doubles the wait to the cap instead of asking every second', async () => {
    const probe = vi.fn(async () => false);
    render(<Harness failures={{ agents: UNREACHABLE }} probe={probe} onRecovered={() => {}} />);

    expect(screen.getByTestId('reconnecting').textContent).toBe('waiting');
    // Nothing happens before the first interval: the wait is a delay, not an immediate poll.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(999);
    });
    expect(probe).not.toHaveBeenCalled();

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1);
    });
    expect(probe).toHaveBeenCalledTimes(1);

    // 1 s, 2 s, 4 s, 8 s, then the cap: the probes land at 1, 3, 7, 15 and 25 seconds.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(23_000);
    });
    expect(probe).toHaveBeenCalledTimes(4);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1_000);
    });
    expect(probe).toHaveBeenCalledTimes(5);
    expect(screen.getByTestId('attempt').textContent).toBe('5');

    // The cap is what keeps a long upgrade from turning one tab into a load: nine seconds pass with no probe.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(9_000);
    });
    expect(probe).toHaveBeenCalledTimes(5);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1_000);
    });
    expect(probe).toHaveBeenCalledTimes(6);
  });

  it('recovers once, and only once, when a probe is finally answered', async () => {
    let up = false;
    const probe = vi.fn(async () => up);
    const onRecovered = vi.fn();
    render(<Harness failures={{ agents: UNREACHABLE }} probe={probe} onRecovered={onRecovered} />);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(3_000);
    });
    expect(onRecovered).not.toHaveBeenCalled();

    up = true;
    await act(async () => {
      await vi.advanceTimersByTimeAsync(4_000);
    });
    expect(onRecovered).toHaveBeenCalledTimes(1);

    // The wait is over: no further probe is scheduled behind the shell's back.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(60_000);
    });
    expect(onRecovered).toHaveBeenCalledTimes(1);
  });

  it('counts the delay from the attempt number, one second doubling to ten', () => {
    expect([0, 1, 2, 3, 4, 9].map(backoffDelay)).toEqual([
      1_000, 2_000, 4_000, 8_000, 10_000, 10_000,
    ]);
  });
});
