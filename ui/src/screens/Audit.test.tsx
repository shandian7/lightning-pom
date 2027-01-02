// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactElement } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AuditScreen } from './Audit';
import { ChainCard } from './audit/ChainCard';
import type { Failure } from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';

/**
 * The two gaps this screen used to leave: the machine-facing watch reading, and the forward end of the
 * audit chain. Both are reads, and both keep their own answer shape - the watch has no account counts, and
 * the forward page carries `possiblyMore` rather than `hasOlder`.
 */

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

function renderWith(report: Reporter, element: ReactElement) {
  return render(<FailureReporterProvider report={report}>{element}</FailureReporterProvider>);
}

type Handler = (url: string) => Promise<Response>;
let handler: Handler;

beforeEach(() => {
  handler = async () => answered(404, {});
  // The screen's section is a fragment segment; a test that forgets to name one would read whatever the
  // previous test left in the address bar. Start every case on the default section.
  window.history.replaceState({}, '', '/#/audit');
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => handler(url)),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function reporter() {
  const slots = new Map<string, ReturnType<typeof vi.fn<(answer: Failure | null) => void>>>();
  const report: Reporter = (owner: string) => {
    let write = slots.get(owner);
    if (write === undefined) {
      write = vi.fn<(answer: Failure | null) => void>();
      slots.set(owner, write);
    }
    return write;
  };
  return { report, slots };
}

function entry(seq: number, action: string) {
  return {
    seq,
    id: `event-${seq}`,
    occurredAtEpochMillis: Date.parse('2026-11-11T09:00:00Z'),
    actor: 'operator',
    action,
    target: '',
    detail: '',
    hash: `hash-${seq}`,
    prevHash: `hash-${seq - 1}`,
    sourceIp: null,
    ipScope: 'NONE',
    ipLocation: null,
  };
}

function descending(from: number, to: number) {
  const rows = [];
  for (let seq = from; seq >= to; seq -= 1) {
    rows.push(entry(seq, `event-${seq}`));
  }
  return rows;
}

function ascending(from: number, to: number) {
  const rows = [];
  for (let seq = from; seq <= to; seq += 1) {
    rows.push(entry(seq, `event-${seq}`));
  }
  return rows;
}

const SUMMARY = {
  staleMinutes: 15,
  members: 4,
  activeOwners: 2,
  cannotSignIn: 1,
  owingPasswordChange: 1,
  agents: 3,
  revokedAgents: 1,
  staleAgents: 0,
  inFlightTransfers: 2,
  cancelRequestedTransfers: 0,
  stalledInFlightTransfers: 0,
  expiredAbortInstructions: 0,
  auditGaps: 0,
  complete: true,
  judged: true,
  flags: [],
};

const WATCH = {
  staleMinutes: 15,
  agents: 3,
  revokedAgents: 1,
  staleAgents: 0,
  inFlightTransfers: 2,
  cancelRequestedTransfers: 0,
  stalledInFlightTransfers: 0,
  expiredAbortInstructions: 0,
  auditGaps: 0,
  complete: true,
  judged: true,
  flags: [],
};

const HEALTH = { events: 10, intact: true, brokenAtSeq: null, complete: true };

describe('the audit and operations screen', () => {
  it('opens the section the fragment names, and writes the fragment back when a tab is picked', async () => {
    handler = async (url) => {
      if (url.startsWith('/api/v1/ops/summary')) {
        return answered(200, SUMMARY);
      }
      if (url === '/api/v1/audit/health') {
        return answered(200, HEALTH);
      }
      if (url.startsWith('/api/v1/audit/tail')) {
        return answered(200, {
          entries: [entry(10, 'tail-event')],
          intact: true,
          brokenAtSeq: null,
          hasOlder: false,
        });
      }
      return answered(404, {});
    };
    window.history.replaceState({}, '', '/#/audit/chain');
    const { report } = reporter();
    const user = userEvent.setup({ delay: 0 });

    renderWith(report, <AuditScreen />);

    await screen.findByText('tail-event');
    expect(screen.getByRole('tab', { name: '审计链' }).getAttribute('aria-selected')).toBe('true');
    // A section that is not on screen is not a section that pre-read: the summary's read never went out.
    expect(screen.queryByText('成员')).toBeNull();

    await user.click(screen.getByRole('tab', { name: '运维摘要' }));
    expect(window.location.hash).toBe('#/audit/ops');
    await screen.findByText('成员');
  });

  it('switches to the watch view and leaves the account counts out', async () => {
    let watchUrl: string | null = null;
    handler = async (url) => {
      if (url.startsWith('/api/v1/ops/summary')) {
        return answered(200, SUMMARY);
      }
      if (url.startsWith('/api/v1/ops/watch')) {
        watchUrl = url;
        return answered(200, WATCH);
      }
      if (url.startsWith('/api/v1/audit/tail')) {
        return answered(200, {
          entries: [entry(10, 'tail-event')],
          intact: true,
          brokenAtSeq: null,
          hasOlder: false,
        });
      }
      if (url === '/api/v1/audit/health') {
        return answered(200, HEALTH);
      }
      return answered(404, {});
    };
    const { report } = reporter();

    renderWith(report, <AuditScreen />);
    await screen.findByText('成员');

    await userEvent.setup({ delay: 0 }).click(screen.getByText('监控面'));

    await waitFor(() => expect(watchUrl).toContain('/api/v1/ops/watch?staleMinutes=15'));
    expect(screen.queryByText('成员')).toBeNull();
    expect(screen.getByText(/监控面去掉了/)).toBeTruthy();
  });

  it('does not claim the chain is empty when the read was refused', async () => {
    handler = async (url) => {
      if (url.startsWith('/api/v1/ops/summary')) {
        return answered(200, SUMMARY);
      }
      if (url.startsWith('/api/v1/audit/tail')) {
        return answered(403, { error: 'principal may not READ_AUDIT', code: 'FORBIDDEN' });
      }
      if (url === '/api/v1/audit/health') {
        return answered(200, HEALTH);
      }
      return answered(404, {});
    };
    const { report } = reporter();
    window.history.replaceState({}, '', '/#/audit/chain');

    renderWith(report, <AuditScreen />);

    await screen.findByText('没读到审计链');
    expect(screen.queryByText('这个租户的链上还没有事件')).toBeNull();
  });

  it('reads the chain from its head and walks forward with afterSeq', async () => {
    const headUrls: string[] = [];
    handler = async (url) => {
      if (url.startsWith('/api/v1/ops/summary')) {
        return answered(200, SUMMARY);
      }
      if (url.startsWith('/api/v1/audit/tail')) {
        return answered(200, {
          entries: [entry(10, 'tail-event')],
          intact: true,
          brokenAtSeq: null,
          hasOlder: false,
        });
      }
      if (url === '/api/v1/audit/health') {
        return answered(200, HEALTH);
      }
      if (url.startsWith('/api/v1/audit?')) {
        headUrls.push(url);
        return answered(
          200,
          url.includes('afterSeq=0')
            ? {
                entries: [entry(1, 'head-event-1'), entry(2, 'head-event-2')],
                intact: true,
                brokenAtSeq: null,
                possiblyMore: true,
              }
            : {
                entries: [entry(3, 'head-event-3')],
                intact: true,
                brokenAtSeq: null,
                possiblyMore: false,
              },
        );
      }
      return answered(404, {});
    };
    const { report } = reporter();
    window.history.replaceState({}, '', '/#/audit/chain');

    renderWith(report, <AuditScreen />);
    await screen.findByText('tail-event');

    await userEvent.setup({ delay: 0 }).click(screen.getByText('链头在前'));
    await screen.findByText('head-event-1');
    expect(headUrls[0]).toBe('/api/v1/audit?afterSeq=0&limit=50');

    await userEvent.setup({ delay: 0 }).click(screen.getByRole('button', { name: /向\s*前\s*翻/ }));
    await screen.findByText('head-event-3');
    expect(headUrls.at(-1)).toBe('/api/v1/audit?afterSeq=2&limit=50');
  });

  // Five sequential popup interactions: on a loaded runner the default 5s can expire mid-way.
  it('numbers tail pages as segments and jumps to a seq without breaking the cursor', {
    timeout: 15000,
  }, async () => {
    const urls: string[] = [];
    handler = async (url) => {
      urls.push(url);
      if (url === '/api/v1/audit/health') {
        return answered(200, { events: 120, intact: true, brokenAtSeq: null, complete: true });
      }
      if (url === '/api/v1/audit/tail?limit=50') {
        return answered(200, {
          entries: descending(120, 71),
          intact: true,
          brokenAtSeq: null,
          hasOlder: true,
        });
      }
      if (url === '/api/v1/audit/tail?beforeSeq=71&limit=50') {
        return answered(200, {
          entries: descending(70, 21),
          intact: true,
          brokenAtSeq: null,
          hasOlder: true,
        });
      }
      if (url === '/api/v1/audit/tail?beforeSeq=11&limit=50') {
        return answered(200, {
          entries: descending(10, 1),
          intact: true,
          brokenAtSeq: null,
          hasOlder: false,
        });
      }
      return answered(404, {});
    };
    const { report } = reporter();
    const user = userEvent.setup({ delay: 0 });

    renderWith(report, <ChainCard />);

    await screen.findByText('第 1 段 / 共 3 段');
    await user.click(screen.getByRole('button', { name: /更早的 50 条/ }));
    await screen.findByText('第 1–2 段 / 共 3 段');

    await user.type(screen.getByRole('spinbutton'), '10');
    await user.click(screen.getByRole('button', { name: /定\s*位/ }));
    await screen.findByText('第 3 段 / 共 3 段');
    expect(urls).toContain('/api/v1/audit/tail?beforeSeq=11&limit=50');

    const readsBeforeBack = urls.length;
    await user.click(screen.getByRole('button', { name: /回到定位前/ }));
    await screen.findByText('第 1–2 段 / 共 3 段');
    expect(urls.length).toBe(readsBeforeBack);
    expect(screen.queryByRole('button', { name: /回到定位前/ })).toBeNull();
  });

  it('jumps to the segment that holds a seq when reading from the head', async () => {
    const headUrls: string[] = [];
    handler = async (url) => {
      if (url === '/api/v1/audit/health') {
        return answered(200, { events: 120, intact: true, brokenAtSeq: null, complete: true });
      }
      if (url.startsWith('/api/v1/audit/tail')) {
        return answered(200, {
          entries: [entry(120, 'tail-event')],
          intact: true,
          brokenAtSeq: null,
          hasOlder: false,
        });
      }
      if (url.startsWith('/api/v1/audit?')) {
        headUrls.push(url);
        if (url === '/api/v1/audit?afterSeq=0&limit=50') {
          return answered(200, {
            entries: ascending(1, 50),
            intact: true,
            brokenAtSeq: null,
            possiblyMore: true,
          });
        }
        if (url === '/api/v1/audit?afterSeq=50&limit=50') {
          return answered(200, {
            entries: ascending(51, 100),
            intact: true,
            brokenAtSeq: null,
            possiblyMore: true,
          });
        }
        return answered(200, {
          entries: [],
          intact: true,
          brokenAtSeq: null,
          possiblyMore: false,
        });
      }
      return answered(404, {});
    };
    const { report } = reporter();
    const user = userEvent.setup({ delay: 0 });

    renderWith(report, <ChainCard />);
    await screen.findByText('tail-event');

    await user.click(screen.getByText('链头在前'));
    await screen.findByText('event-1');
    expect(screen.getByText('第 1 段 / 共 3 段')).toBeTruthy();

    await user.type(screen.getByRole('spinbutton'), '75');
    await user.click(screen.getByRole('button', { name: /定\s*位/ }));
    await screen.findByText('event-51');
    expect(screen.getByText('第 2 段 / 共 3 段')).toBeTruthy();
    expect(headUrls.at(-1)).toBe('/api/v1/audit?afterSeq=50&limit=50');
  });

  it('keeps a refused chain read on the card and retries it there', async () => {
    let refused = true;
    handler = async (url) => {
      if (url === '/api/v1/audit/health') {
        return answered(200, HEALTH);
      }
      if (url.startsWith('/api/v1/audit/tail')) {
        if (refused) {
          refused = false;
          return answered(403, { error: 'principal may not READ_AUDIT', code: 'FORBIDDEN' });
        }
        return answered(200, {
          entries: [entry(10, 'tail-event')],
          intact: true,
          brokenAtSeq: null,
          hasOlder: false,
        });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    renderWith(report, <ChainCard />);

    expect(await screen.findByText('这个账号在当前租户里做不了这件事')).toBeTruthy();
    await userEvent.setup({ delay: 0 }).click(screen.getByRole('button', { name: /重\s*试/ }));
    await screen.findByText('tail-event');
    expect(screen.queryByText('这个账号在当前租户里做不了这件事')).toBeNull();
  });

  it('keeps a refused ops read on the summary card and retries it there', async () => {
    let refused = true;
    handler = async (url) => {
      if (url.startsWith('/api/v1/ops/summary')) {
        if (refused) {
          refused = false;
          return answered(403, { error: 'principal may not READ_OPS', code: 'FORBIDDEN' });
        }
        return answered(200, SUMMARY);
      }
      return answered(404, {});
    };
    const { report } = reporter();
    window.history.replaceState({}, '', '/#/audit/ops');

    renderWith(report, <AuditScreen />);

    expect(await screen.findByText('这个账号在当前租户里做不了这件事')).toBeTruthy();
    expect(screen.queryByText('成员')).toBeNull();

    await userEvent.setup({ delay: 0 }).click(screen.getByRole('button', { name: /重\s*试/ }));
    await screen.findByText('成员');
    expect(screen.queryByText('这个账号在当前租户里做不了这件事')).toBeNull();
  });
});
