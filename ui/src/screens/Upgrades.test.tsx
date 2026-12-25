// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PermissionView } from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';
import { PermissionProvider } from '../permissions/PermissionProvider';
import { PERMISSIVE } from '../test/permissions';
import { UpgradesScreen } from './Upgrades';

const AGENT = {
  id: 'ag-1',
  name: 'edge-1',
  publicKeyFingerprint: 'SHA-256:abc',
  agentVersion: '1.0.0',
  enrolledAtEpochMillis: Date.parse('2026-11-11T08:00:00Z'),
  lastSeenAtEpochMillis: Date.parse('2026-11-11T09:00:00Z'),
  revokedAtEpochMillis: null as string | null,
  versionMatches: true,
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

const calls: { url: string; method: string; body: unknown }[] = [];

const write = vi.fn();
const report: Reporter = () => write;

let answer: (url: string, init?: RequestInit) => Promise<Response>;

beforeEach(() => {
  calls.length = 0;
  write.mockClear();
  answer = async () => json([]);
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string | URL, init?: RequestInit) => {
      const text = String(url);
      calls.push({ url: text, method: init?.method ?? 'GET', body: init?.body });
      return answer(text, init);
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  window.location.hash = '';
});

function renderWith(over: Partial<PermissionView>) {
  return render(
    <PermissionProvider tenant="t-1" loader={async () => ({ ...PERMISSIVE, ...over })}>
      <FailureReporterProvider report={report}>
        <UpgradesScreen />
      </FailureReporterProvider>
    </PermissionProvider>,
  );
}

/**
 * The two halves of the upgrade screen are two different powers, so the screen's whole job is to offer the
 * one the caller may use and nothing else. A section that is not theirs is not rendered - not merely hidden -
 * which is what these three cases hold.
 */
describe('the upgrade screen', () => {
  it('opens on the check-and-progress face for a platform administrator', async () => {
    answer = async (url) => {
      if (url.startsWith('/api/v1/updates/check')) {
        return json({
          platform: { status: 'UP_TO_DATE', currentVersion: '0.0.1', latest: null, detail: '' },
          agents: [],
          checkedAt: new Date().toISOString(),
        });
      }
      if (url.startsWith('/api/v1/updates/jobs')) {
        return json([]);
      }
      return url.endsWith('/system/upgrades') ? json([]) : json({ records: [], truncated: false });
    };
    renderWith({ platformAdmin: true });

    // The card's title and its button share the words, so the assertion counts both.
    expect((await screen.findAllByText('检查更新')).length).toBeGreaterThan(0);
    expect(screen.getByText('升级进度')).toBeTruthy();
    expect(screen.getByRole('tab', { name: '平台升级' }).getAttribute('aria-selected')).toBe(
      'true',
    );
    // The manual precheck form is gone: the check is a stage of the executor, and the history table is the
    // evidence it leaves behind.
    expect(screen.queryByText('开始预检')).toBeNull();
  });

  it('opens on the machine picker for whoever may revoke a machine', async () => {
    answer = async (url) =>
      url.startsWith('/api/v1/agents')
        ? json({ records: [AGENT], truncated: false, total: 1, size: 100, current: 1, pages: 1 })
        : json([]);
    renderWith({ platformAdmin: false });

    expect(await screen.findByText('选择要升级的机器')).toBeTruthy();
    expect(screen.getByRole('tab', { name: 'Agent 升级' }).getAttribute('aria-selected')).toBe(
      'true',
    );
    // The platform half is a platform administrator's; it is absent, not just inactive.
    expect(screen.queryByRole('tab', { name: '平台升级' })).toBeNull();
  });

  it('loads the remaining roster pages in bounded batches', async () => {
    let releaseSecond = () => {};
    const second = new Promise<Response>((resolve) => {
      releaseSecond = () =>
        resolve(
          json({
            records: [{ ...AGENT, id: 'ag-2', name: 'edge-2' }],
            total: 5,
            size: 100,
            current: 2,
            pages: 5,
          }),
        );
    });
    answer = async (url) => {
      if (!url.startsWith('/api/v1/agents?')) return json([]);
      const current = Number(new URL(url, 'http://localhost').searchParams.get('current'));
      if (current === 2) return second;
      return json({
        records: [{ ...AGENT, id: `ag-${current}`, name: `edge-${current}` }],
        total: 5,
        size: 100,
        current,
        pages: 5,
      });
    };
    renderWith({ platformAdmin: false });

    try {
      await waitFor(() => {
        expect(calls.some((call) => call.url === '/api/v1/agents?current=3&size=100')).toBe(true);
        expect(calls.some((call) => call.url === '/api/v1/agents?current=4&size=100')).toBe(true);
        expect(calls.some((call) => call.url === '/api/v1/agents?current=5&size=100')).toBe(false);
      });
      releaseSecond();
      await waitFor(() => {
        expect(calls.some((call) => call.url === '/api/v1/agents?current=5&size=100')).toBe(true);
      });
    } finally {
      releaseSecond();
    }
  });

  it('refuses a caller who may use neither half', async () => {
    renderWith({ platformAdmin: false, buttons: [] });

    expect(await screen.findByText('你没有可用的升级功能')).toBeTruthy();
  });
});

describe('the upgrade executor', () => {
  const CHECK_AVAILABLE = {
    platform: {
      status: 'AVAILABLE',
      currentVersion: '1.0.0',
      latest: {
        component: 'platform',
        version: '2.0.0',
        packageName: 'lightning-2.0.0.jar',
        sha256: 'a'.repeat(64),
        sizeBytes: 1,
        signature: 'sig',
        downloadUrl: 'https://example.test/lightning-2.0.0.jar',
        notes: '',
        publishedAt: '2026-11-01T00:00:00Z',
      },
      detail: '',
    },
    agents: [],
    checkedAt: '2026-11-18T00:00:00Z',
  };

  const JOB = {
    id: 'job-1',
    target: 'PLATFORM',
    tenantId: null,
    agentId: null,
    fromVersion: '1.0.0',
    toVersion: '2.0.0',
    stage: 'VERIFYING',
    percent: 10,
    detail: '',
    packageName: 'lightning-2.0.0.jar',
    packageSha256: 'a'.repeat(64),
    createdBy: 'admin',
    createdAt: '2026-11-18T00:00:00Z',
    updatedAt: '2026-11-18T00:00:00Z',
    inFlight: true,
  };

  const PRECHECK = {
    id: 'up-1',
    agentId: 'ag-1',
    packageName: 'lightning-agent-2.0.0.pkg',
    fromVersion: '1.0.0',
    toVersion: '2.0.0',
    status: 'READY',
    detail: '',
    createdAtEpochMillis: Date.parse('2026-11-18T00:00:00Z'),
    updatedAtEpochMillis: Date.parse('2026-11-18T00:00:00Z'),
  };

  it('keeps a refused update check on its card and retries it there', async () => {
    let refused = true;
    answer = async (url) => {
      if (url.startsWith('/api/v1/updates/check')) {
        if (refused) {
          refused = false;
          return json({ error: 'principal may not CHECK_UPDATES', code: 'FORBIDDEN' }, 403);
        }
        return json(CHECK_AVAILABLE);
      }
      if (url.startsWith('/api/v1/updates/jobs') || url.endsWith('/system/upgrades')) {
        return json([]);
      }
      return json({ records: [], truncated: false });
    };
    const user = userEvent.setup();
    renderWith({ platformAdmin: true });

    expect(await screen.findByText('这个账号在当前租户里做不了这件事')).toBeTruthy();
    const reads = calls.filter((call) => call.url.startsWith('/api/v1/updates/check')).length;

    await user.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByText('有更新')).not.toBeNull();
    expect(calls.filter((call) => call.url.startsWith('/api/v1/updates/check')).length).toBe(
      reads + 1,
    );
    expect(screen.queryByText('这个账号在当前租户里做不了这件事')).toBeNull();
  });

  it('checks for updates when asked and shows the platform answer', async () => {
    answer = async (url) => {
      if (url.startsWith('/api/v1/updates/check')) {
        return json(CHECK_AVAILABLE);
      }
      if (url.startsWith('/api/v1/updates/jobs')) {
        return json([]);
      }
      if (url.endsWith('/system/upgrades')) {
        return json([]);
      }
      return json({ records: [], truncated: false });
    };
    const user = userEvent.setup();
    renderWith({ platformAdmin: true });

    expect(await screen.findByText('有更新')).not.toBeNull();
    expect(screen.getByText(/1\.0\.0/)).not.toBeNull();
    expect(screen.getByText(/2\.0\.0/)).not.toBeNull();
    // The card reads once on mount; the button is what the operator asks with.
    const before = calls.filter((call) => call.url.startsWith('/api/v1/updates/check')).length;
    expect(before).toBe(1);

    // The button carries an icon, so its accessible name is `reload 检查更新`.
    await user.click(screen.getByRole('button', { name: /检查更新/ }));

    await waitFor(() =>
      expect(calls.filter((call) => call.url.startsWith('/api/v1/updates/check')).length).toBe(
        before + 1,
      ),
    );
  });

  it('asks before starting the platform upgrade, then opens the job', async () => {
    answer = async (url) => {
      if (url.startsWith('/api/v1/updates/check')) {
        return json(CHECK_AVAILABLE);
      }
      if (url.startsWith('/api/v1/updates/platform/jobs')) {
        return json(JOB);
      }
      if (url.startsWith('/api/v1/updates/jobs')) {
        return json([JOB]);
      }
      if (url.endsWith('/system/upgrades')) {
        return json([]);
      }
      if (url === '/api/v1/csrf') {
        return json({ token: 't', headerName: 'X-CSRF' });
      }
      return json({ records: [], truncated: false });
    };
    const user = userEvent.setup();
    renderWith({ platformAdmin: true });
    await screen.findByText('有更新');

    const started = () =>
      calls.some((call) => call.url === '/api/v1/updates/platform/jobs' && call.method === 'POST');
    expect(started()).toBe(false);

    await user.click(screen.getByRole('button', { name: /立即更新/ }));
    const pop = await waitFor(() => {
      const el = document.querySelector('.ant-popconfirm');
      expect(el).not.toBeNull();
      return el as HTMLElement;
    });
    // The confirm is the gate: opening it has not started anything.
    expect(started()).toBe(false);

    const confirm = await waitFor(() => {
      const el = within(pop).queryByRole('button', { name: '立即更新' });
      expect(el).not.toBeNull();
      return el as HTMLElement;
    });
    await user.click(confirm);
    await waitFor(() => expect(started()).toBe(true));
  });

  it('starts an agent upgrade in one action', async () => {
    window.location.hash = '#/upgrades/agent';
    answer = async (url, init) => {
      const method = init?.method ?? 'GET';
      if (url === '/api/v1/csrf') {
        return json({ token: 't', headerName: 'X-CSRF' });
      }
      if (url.includes('/upgrade/precheck')) {
        return json(PRECHECK);
      }
      if (url.includes('/upgrades')) {
        return json([]);
      }
      if (url.includes('/upgrade') && method === 'POST') {
        return json(PRECHECK);
      }
      if (url.startsWith('/api/v1/updates/jobs')) {
        return json([]);
      }
      if (url.startsWith('/api/v1/agents')) {
        return json({ records: [AGENT], total: 1, size: 100, current: 1, pages: 1 });
      }
      return json({ records: [], truncated: false });
    };
    const user = userEvent.setup();
    renderWith({ platformAdmin: false });

    await user.click(await screen.findByRole('combobox'));
    await user.click(await screen.findByText(/edge-1/));

    // No version field to fill: the target is the channel's newest release.
    await user.click(screen.getByRole('button', { name: /开始升级/ }));
    // Replacing the agent binary drops the machine's connection for a moment, so the start confirms first.
    const confirmStart = screen.getAllByRole('button', { name: '开始升级' }).at(-1);
    if (confirmStart === undefined) {
      throw new Error('the upgrade confirm did not open');
    }
    await user.click(confirmStart);

    // One click drives both halves: the platform checks the version and signature, then drives the
    // upgrade; the operator never sees a separate precheck step, and the precheck carries no version.
    await waitFor(() => {
      const precheck = calls.find(
        (call) => call.url === '/api/v1/agents/ag-1/upgrade/precheck' && call.method === 'POST',
      );
      expect(precheck).toBeDefined();
      expect(String(precheck?.body ?? '')).not.toContain('toVersion');
      const start = calls.find(
        (call) => call.url === '/api/v1/agents/ag-1/upgrade' && call.method === 'POST',
      );
      expect(start).toBeDefined();
      expect(JSON.parse(String(start?.body))).toEqual({ upgradeId: 'up-1' });
    });
  });
});
