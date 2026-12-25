// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  AgentsScreen,
  agentStatusOf,
  instructionStateKey,
  matchesAgentStatus,
  runningEmptyKey,
} from './Agents';
import type { FiledInstructionState, RunningCommandsPage } from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';
import { GrantAll } from '../test/permissions';

/**
 * An empty command mirror has two meanings, and the console has to say which one it is showing. The flag is
 * persisted on the roster so any instance can answer it; these cases hold the choice of sentence, including
 * the one where no reading has arrived yet.
 */
function page(advertised: boolean): RunningCommandsPage {
  return {
    observedAtEpochMillis: Date.parse('2026-11-11T12:00:00.000Z'),
    heartbeatIntervalMillis: 15_000,
    runningCommandsAdvertised: advertised,
    commands: [],
  };
}

describe('the sentence an empty command mirror gets', () => {
  it('says the machine never promised a report when the advertisement is absent', () => {
    expect(runningEmptyKey(page(false))).toBe('agents.running.neverReported');
  });

  it('says the mirror holds nothing when the machine did promise a report', () => {
    expect(runningEmptyKey(page(true))).toBe('agents.running.empty');
  });

  it('does not claim a machine never promised anything before the first reading arrives', () => {
    expect(runningEmptyKey(null)).toBe('agents.running.empty');
  });
});

describe('the sentence a filed stop instruction gets', () => {
  it('gives each of the four states its own sentence', () => {
    const states: FiledInstructionState[] = ['PENDING', 'DELIVERED', 'EXPIRED', 'ABSENT'];
    const keys = states.map(instructionStateKey);
    expect(new Set(keys).size).toBe(4);
    expect(keys).toEqual([
      'agents.instruction.pending',
      'agents.instruction.delivered',
      'agents.instruction.expired',
      'agents.instruction.absent',
    ]);
  });

  it('does not answer a delivered stop with the pending sentence', () => {
    expect(instructionStateKey('DELIVERED')).not.toBe(instructionStateKey('PENDING'));
    expect(instructionStateKey('EXPIRED')).not.toBe(instructionStateKey('ABSENT'));
  });
});

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

type Handler = (url: string, init?: RequestInit) => Promise<Response>;
let handler: Handler;

beforeEach(() => {
  handler = async () => answered(404, {});
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) => handler(url, init)),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  // The hash is the router's state and jsdom keeps it across a file; a test that navigates would
  // otherwise leave the next one already inside a detail page.
  window.location.hash = '';
});

const AGENT = {
  id: 'ag-1',
  name: 'edge-1',
  publicKeyFingerprint: 'SHA-256:abc',
  // A mixed deployment may still answer the old field. It is here on purpose: the panel must read the
  // fingerprint only, and the assertion below is what proves that an answer carrying both does not put the
  // key on screen.
  publicKey: '00key',
  agentVersion: '1.0.0',
  enrolledAtEpochMillis: Date.parse('2026-11-11T08:00:00Z'),
  lastSeenAtEpochMillis: Date.parse('2026-11-11T09:00:00Z'),
  revokedAtEpochMillis: null as number | null,
  versionMatches: true,
};

describe('the roster status filter behind the home attention links', () => {
  it('parses only the two deep-link states', () => {
    expect(agentStatusOf('stale')).toBe('stale');
    expect(agentStatusOf('never-seen')).toBe('never-seen');
    expect(agentStatusOf('bogus')).toBeNull();
    expect(agentStatusOf(undefined)).toBeNull();
  });

  it('separates stale from never-seen and excludes revoked machines', () => {
    const now = Date.parse('2026-12-03T12:00:00Z');
    const enrolled = Date.parse('2026-11-01T00:00:00Z');
    const stale = {
      ...AGENT,
      id: 'stale',
      enrolledAtEpochMillis: enrolled,
      lastSeenAtEpochMillis: enrolled + 1_000,
    };
    const never = {
      ...AGENT,
      id: 'never',
      enrolledAtEpochMillis: enrolled,
      lastSeenAtEpochMillis: enrolled,
      revokedAtEpochMillis: null,
    };
    const revoked = { ...AGENT, id: 'revoked', revokedAtEpochMillis: now - 1_000 };
    expect(matchesAgentStatus(stale, 'stale', now)).toBe(true);
    expect(matchesAgentStatus(never, 'never-seen', now)).toBe(true);
    expect(matchesAgentStatus(never, 'stale', now)).toBe(false);
    expect(matchesAgentStatus(revoked, 'stale', now)).toBe(false);
    expect(matchesAgentStatus(revoked, 'never-seen', now)).toBe(false);
  });

  it('restores the filter from the hash and scopes the note to the loaded page', async () => {
    window.location.hash = '#/agents/filter/stale';
    handler = async (url) => {
      if (url === '/api/v1/agents' || url.startsWith('/api/v1/agents?')) {
        return answered(200, { records: [AGENT], truncated: false });
      }
      if (url === '/api/v1/agent-labels') {
        return answered(200, []);
      }
      return answered(404, {});
    };

    render(
      <FailureReporterProvider report={() => vi.fn()}>
        <AgentsScreen />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText('edge-1')).toBeTruthy();
    expect(screen.getByText(/状态筛选只作用于已载入的页/)).toBeTruthy();
  });
});

describe('the machine panel', () => {
  /**
   * The API answers a fingerprint instead of the key, and the panel must not reintroduce the raw value: the
   * whole point of the answer's shape is that a console session never holds the machine's public key.
   */
  it('shows the key fingerprint and never a raw public key', async () => {
    handler = async (url) => {
      if (url === '/api/v1/agents') {
        return answered(200, { records: [AGENT], truncated: false });
      }
      if (url === '/api/v1/agents/ag-1/commands?limit=50') {
        return answered(200, {
          observedAtEpochMillis: Date.parse('2026-11-11T09:00:00Z'),
          heartbeatIntervalMillis: 15_000,
          runningCommandsAdvertised: false,
          commands: [],
        });
      }
      return answered(404, {});
    };
    const report: Reporter = () => vi.fn();

    render(
      <FailureReporterProvider report={report}>
        <AgentsScreen />
      </FailureReporterProvider>,
    );
    await screen.findByText('edge-1');
    await userEvent.setup().click(screen.getByRole('button', { name: /详\s*情/ }));

    await screen.findByText('SHA-256:abc');
    expect(screen.getByText('公钥指纹')).toBeTruthy();
    expect(screen.queryByText('00key')).toBeNull();
  });
});

describe('the roster read', () => {
  /**
   * A refused roster stays beside its table instead of taking over the shell's alert region, and the retry
   * is the same read the refresh button makes - not a second request path that can drift.
   */
  it('keeps a refused roster beside the table and re-reads on retry', async () => {
    let reads = 0;
    let failing = true;
    handler = async (url) => {
      if (url === '/api/v1/agents' || url.startsWith('/api/v1/agents?')) {
        reads += 1;
        return failing
          ? answered(503, { error: 'boom', code: 'INTERNAL_ERROR' })
          : answered(200, { records: [AGENT], truncated: false });
      }
      if (url === '/api/v1/agent-labels') {
        return answered(200, []);
      }
      return answered(404, {});
    };
    const slot = vi.fn();
    const report: Reporter = () => slot;

    render(
      <FailureReporterProvider report={report}>
        <AgentsScreen />
      </FailureReporterProvider>,
    );

    await waitFor(() => expect(document.querySelector('.lp-inline-failures')).not.toBeNull());
    // Only the cleared answer reaches the shell: a read-level refusal is the page's.
    expect(slot.mock.calls.some(([answer]) => answer !== null)).toBe(false);

    const before = reads;
    failing = false;
    await userEvent.setup().click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByText('edge-1')).toBeTruthy();
    expect(reads).toBeGreaterThan(before);
    expect(document.querySelector('.lp-inline-failures')).toBeNull();
  });
});

describe("the roster's own actions", () => {
  /** The enrollment code is shown once; the roster is where the code is minted from. */
  it('mints an enrollment code from the roster', async () => {
    let postBody: string | null = null;
    handler = async (url, init) => {
      if (url === '/api/v1/agents') {
        return answered(200, { records: [AGENT], truncated: false });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/enrollment-codes' && init?.method === 'POST') {
        postBody = String(init.body);
        return answered(201, {
          code: 'one-shot-code',
          expiresAtEpochMillis: Date.parse('2026-11-11T10:00:00Z'),
        });
      }
      return answered(404, {});
    };
    const report: Reporter = () => vi.fn();
    const user = userEvent.setup();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <AgentsScreen />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('edge-1');
    await user.click(screen.getByRole('button', { name: /纳\s*管/ }));

    await user.type(screen.getByLabelText('机器名（最多 64 字）'), 'build-01');
    await user.click(screen.getByRole('button', { name: /铸一个码/ }));

    await screen.findByText('one-shot-code');
    expect(JSON.parse(postBody ?? '{}')).toMatchObject({ agentName: 'build-01', ttlSeconds: 600 });
  });

  it('revokes a machine from its own page', async () => {
    handler = async (url, init) => {
      if (url === '/api/v1/agents') {
        return answered(200, { records: [AGENT], truncated: false });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/agents/ag-1' && init?.method === 'DELETE') {
        return answered(200, {
          ...AGENT,
          revokedAtEpochMillis: Date.parse('2026-11-11T10:00:00Z'),
        });
      }
      return answered(404, {});
    };
    const report: Reporter = () => vi.fn();
    const user = userEvent.setup();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <AgentsScreen />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('edge-1');
    await user.click(screen.getByRole('button', { name: /详\s*情/ }));
    await screen.findByRole('button', { name: /返\s*回\s*机\s*器\s*列\s*表/ });

    await user.click(screen.getByRole('button', { name: /撤\s*销/ }));
    const confirm = await waitFor(() => {
      const button = document.querySelector<HTMLButtonElement>(
        '.ant-popconfirm-buttons .ant-btn-primary',
      );
      if (button === null) {
        throw new Error('the revoke confirm did not open');
      }
      return button;
    });
    await user.click(confirm);

    expect((await screen.findAllByText(/已撤销/)).length).toBeGreaterThan(0);
  });
});
