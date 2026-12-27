// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { App as AntApp, Modal } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Failure, PermissionView } from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';
import { PermissionProvider } from '../permissions/PermissionProvider';
import { PERMISSIVE } from '../test/permissions';
import { PipelinesScreen } from './Pipelines';

const SUMMARY = {
  id: 'pipe-1',
  name: 'release',
  enabled: true,
  definitionVersion: 1,
  graphEditorEnabled: true,
  lastRunStatus: 'RUNNING',
  activeRunId: 'run-1',
  lastRunAtEpochMillis: 1,
  updatedAtEpochMillis: 2,
};
const DEFINITION = {
  ...SUMMARY,
  description: 'ship it',
  nextRunNo: 2,
  createdAtEpochMillis: 1,
  stages: [
    {
      stageKey: 'build-app',
      kind: 'BUILD',
      positionIndex: 0,
      configVersion: 1,
      config: { buildConfigId: 'config-1' },
      configJson: '{}',
      failurePolicy: 'STOP',
      runIf: 'ON_SUCCESS',
      timeoutSeconds: 2100,
      enabled: true,
      parallelGroup: null,
    },
  ],
};
const RUN = {
  id: 'run-1',
  definitionId: 'pipe-1',
  definitionVersion: 1,
  runNo: 1,
  status: 'RUNNING',
  triggerSource: 'MANUAL',
  triggeredBy: 'owner',
  rerunOf: null,
  cancelRequestedAtEpochMillis: null,
  startedAtEpochMillis: 1,
  endedAtEpochMillis: null,
  errorCode: null,
  errorMessage: null,
  definitionSnapshot: { ...DEFINITION, deliveryFailureAffectsRun: false },
};
const STAGE = {
  stageRunId: 'stage-1',
  stageKey: 'build-app',
  attempt: 1,
  targetKey: '',
  status: 'RUNNING',
  configVersion: 1,
  configJson: '{}',
  resolvedConfigJson: '{}',
  targetKind: 'RUNNER',
  targetId: null,
  upstreamStageRunId: null,
  buildRunId: 'build-1',
  releaseBatchId: null,
  releaseBatchIds: [],
  scriptRunId: null,
  commandRunId: null,
  notificationDeliveryId: null,
  runnerId: 'runner-1',
  reason: null,
  errorCode: null,
  errorMessage: null,
  cancelRequestedAtEpochMillis: null,
  cancelAckResult: null,
  cancelAckAtEpochMillis: null,
  startedAtEpochMillis: 1,
  endedAtEpochMillis: null,
  notificationStatus: null,
  notificationAttempts: null,
  notificationLastError: null,
  approval: null,
  rowRole: 'AGGREGATE',
  instanceKey: '',
  instanceIndex: 0,
  matrixValuesJson: '{}',
  aggregateStageRunId: null,
  parentStageRunId: null,
  maxAttempts: 1,
  currentAttempt: 1,
  nextRetryAtEpochMillis: null,
  lastFailureCode: null,
  conditionResult: null,
  joinResult: null,
  outputs: {},
  concurrencyKey: null,
  queueState: null,
  priority: 5,
  queuedAtEpochMillis: null,
  queueExpiresAtEpochMillis: null,
  claimToken: null,
  claimExpiresAtEpochMillis: null,
};
const calls: { url: string; method: string; body?: string | undefined }[] = [];
let answer: (url: string, init?: RequestInit) => Promise<Response>;
// useSessionMachine caches one failure writer per owner for the life of the shell. A fresh vi.fn on
// every `report(owner)` call made effects that depend on that writer reread forever in this harness.
let report: Reporter;

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

beforeEach(() => {
  calls.length = 0;
  const reporters = new Map<string, (answer: Failure | null) => void>();
  report = (owner) => {
    let writer = reporters.get(owner);
    if (writer === undefined) {
      writer = vi.fn();
      reporters.set(owner, writer);
    }
    return writer;
  };
  answer = async (url) => {
    if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
    if (url.endsWith('/triggers')) return json([]);
    if (url.includes('/revisions?'))
      return json({ records: [], total: 0, size: 50, current: 1, pages: 0 });
    if (url.endsWith('/graph')) return json({ nodes: [], edges: [] });
    if (url.startsWith('/api/v1/pipeline-templates?'))
      return json({ records: [], total: 0, size: 200, current: 1, pages: 0 });
    if (url.includes('/chains?'))
      return json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
    if (url.includes('/pipeline-grants?'))
      return json({ records: [], total: 0, size: 200, current: 1, pages: 0 });
    if (url.includes('/tenants/members?') || url.includes('/assets?'))
      return json({ records: [], total: 0, size: 200, current: 1, pages: 0 });
    if (url.endsWith('/platform/tenants')) return json([]);
    if (url.startsWith('/api/v1/agents?'))
      return json({
        records: [
          {
            id: 'agent-1',
            name: 'edge-1',
            publicKeyFingerprint: 'SHA-256:abc',
            agentVersion: 'test',
            enrolledAtEpochMillis: 1,
            lastSeenAtEpochMillis: 2,
            revokedAtEpochMillis: null,
            versionMatches: true,
          },
        ],
        total: 1,
        size: 200,
        current: 1,
        pages: 1,
      });
    // A root with no secondary path keeps the option label exactly the root name.
    if (url.includes('/files/roots'))
      return json([
        { name: 'root-1', path: '', directory: true, sizeBytes: 0, modifiedAtEpochMillis: 0 },
      ]);
    if (url.includes('/chain-events?'))
      return json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
    if (url.startsWith('/api/v1/pipelines?'))
      return json({ records: [SUMMARY], total: 1, size: 10, current: 1, pages: 1 });
    if (url.includes('/runs?'))
      return json({
        records: [
          {
            id: 'run-1',
            runNo: 1,
            status: 'RUNNING',
            triggerSource: 'MANUAL',
            startedAtEpochMillis: 1,
            endedAtEpochMillis: null,
          },
        ],
        nextBeforeRunNo: 1,
      });
    if (url.endsWith('/stages')) return json([STAGE]);
    if (url.includes('/logs?'))
      return json({
        entries: [{ seq: 1, stream: 'STDOUT', text: 'building' }],
        nextSeq: 2,
        done: true,
        truncated: false,
      });
    if (url.endsWith('/artifacts')) return json([]);
    if (url.includes('/manifest?'))
      return json({
        entries: [{ name: 'app.jar', kind: 'FILE', sizeBytes: 4 }],
        nextAfterPath: null,
        hasMore: false,
      });
    if (url.includes('/download?')) return new Response('jar');
    if (url.startsWith('/api/v1/pipeline-runs/')) return json(RUN);
    return json(DEFINITION);
  };
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string | URL, init?: RequestInit) => {
      const text = String(url);
      calls.push({
        url: text,
        method: init?.method ?? 'GET',
        body: init?.body ? String(init.body) : undefined,
      });
      return answer(text, init);
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  document.querySelectorAll('.lp-return-scroll-fixture').forEach((element) => {
    element.remove();
  });
  window.sessionStorage.removeItem('lp-pipelines-return-context');
  window.history.replaceState(null, '', '#');
  document.querySelectorAll('.ant-modal-root, .ant-select-dropdown').forEach((el) => {
    el.remove();
  });
  vi.restoreAllMocks();
});

function setHash(hash: string) {
  window.history.replaceState(null, '', hash);
  window.dispatchEvent(new HashChangeEvent('hashchange'));
}

function renderWith(actions: string[] = PERMISSIVE.actions, platformAdmin = true) {
  const permissions: PermissionView = { ...PERMISSIVE, actions, platformAdmin };
  // The screen reads message/modal through antd's App context for its write confirmations, so the test
  // wraps it the way the real shell does.
  return render(
    <AntApp>
      <PermissionProvider tenant="t-1" loader={async () => permissions}>
        <FailureReporterProvider report={report}>
          <PipelinesScreen />
        </FailureReporterProvider>
      </PermissionProvider>
    </AntApp>,
  );
}

describe('pipeline screens', () => {
  it('renders a cross-tenant run summary without requesting stages or artifacts', async () => {
    setHash('#/pipelines/runs/child-definition/child-run');
    answer = async (url) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url === '/api/v1/pipeline-runs/child-run') {
        return json({
          id: 'child-run',
          definitionId: 'child-definition',
          status: 'SUCCEEDED',
          errorCode: null,
          errorMessage: null,
          startedAtEpochMillis: 1,
          endedAtEpochMillis: 2,
          outputsAllowed: false,
          outputs: {},
        });
      }
      return json([]);
    };

    renderWith();

    expect(await screen.findByText('跨租户运行')).toBeTruthy();
    expect(screen.getByText('当前授权不包含跨租户输出读取权限。')).toBeTruthy();
    expect(calls.some((call) => call.url.endsWith('/stages'))).toBe(false);
    expect(calls.some((call) => call.url.endsWith('/artifacts'))).toBe(false);
    expect(calls.some((call) => call.url.includes('/logs?'))).toBe(false);
  });

  it('offers global admission management to a caller holding MANAGE_PIPELINE_QUOTA without tenant read rights', async () => {
    setHash('#/pipelines');
    renderWith(['MANAGE_PIPELINE_QUOTA']);
    expect(await screen.findByRole('button', { name: '准入队列与配额' })).toBeTruthy();
    expect(calls.some((call) => call.url.startsWith('/api/v1/pipelines?'))).toBe(false);
  });

  it.each([
    ['#/pipelines/templates', ['READ_PIPELINES']],
    ['#/pipelines/pipe-1', ['READ_PIPELINES']],
    ['#/pipelines/runs/pipe-1/run-1', ['READ_PIPELINES']],
    ['#/pipelines/grants', ['READ_PIPELINE_DETAILS']],
  ])('refuses %s without its page action', async (hash, actions) => {
    setHash(hash);
    renderWith(actions, false);

    expect(await screen.findByText('当前角色没有这一页的权限。')).toBeTruthy();
    expect(calls).toHaveLength(0);
  });

  it('refuses the admission page without a platform administrator', async () => {
    setHash('#/pipelines/admission');
    renderWith([], false);

    expect(await screen.findByText('当前角色没有这一页的权限。')).toBeTruthy();
    expect(calls).toHaveLength(0);
  });

  it('shows run in the row and dry run behind the row menu to an operator without definition write', async () => {
    setHash('#/pipelines');
    renderWith(['READ_PIPELINES', 'READ_PIPELINE_DETAILS', 'RUN_PIPELINES'], false);

    expect(await screen.findByText('release')).toBeTruthy();
    expect(screen.getByRole('button', { name: /运\s*行/ })).toBeTruthy();
    // Hover is the primary trigger (click toggles), so the test opens the menu the way a pointer does.
    fireEvent.mouseEnter(screen.getByRole('button', { name: '更多' }));
    expect(await screen.findByRole('menuitem', { name: /干\s*跑/ })).toBeTruthy();
    expect(screen.queryByRole('menuitem', { name: '复制' })).toBeNull();
    expect(screen.queryByRole('button', { name: '新建流水线' })).toBeNull();
  });

  it('sends dryRun=true from the dry-run action', async () => {
    const user = userEvent.setup();
    setHash('#/pipelines');
    renderWith(['READ_PIPELINES', 'READ_PIPELINE_DETAILS', 'RUN_PIPELINES'], false);

    await screen.findByText('release');
    fireEvent.mouseEnter(screen.getByRole('button', { name: '更多' }));
    await user.click(await screen.findByRole('menuitem', { name: /干\s*跑/ }));
    await waitFor(() => {
      const post = calls.find((call) => call.url.endsWith('/runs') && call.method === 'POST');
      expect(post?.body).toContain('"dryRun":true');
    });
  });

  it('shows OBSERVER the list and status without detail or write actions', async () => {
    setHash('#/pipelines');
    renderWith(['READ_PIPELINES'], false);

    expect(await screen.findByText('release')).toBeTruthy();
    expect(screen.getByText('运行中')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /详\s*情/ })).toBeNull();
    expect(screen.queryByRole('button', { name: '新建流水线' })).toBeNull();
    expect(screen.queryByRole('button', { name: /运\s*行/ })).toBeNull();
  });

  it('opens a definition and its run history for a detailed reader', async () => {
    const user = userEvent.setup();
    setHash('#/pipelines');
    renderWith();

    await screen.findByText('release');
    await user.click(screen.getByRole('button', { name: /详\s*情/ }));
    expect(await screen.findByText('ship it')).toBeTruthy();
    expect((await screen.findAllByText(/build-app/)).length).toBeGreaterThan(0);
    expect(screen.getByText('手动')).toBeTruthy();
  });

  it('renders the run timeline and reads logs from the server cursor', async () => {
    const user = userEvent.setup();
    setHash('#/pipelines/runs/pipe-1/run-1');
    renderWith();

    expect(await screen.findByText(/build-app/)).toBeTruthy();
    expect(screen.getByText('构建运行: build-1').closest('a')?.getAttribute('href')).toBe(
      '#/builds/configs/config-1/runs/build-1',
    );
    expect(screen.getByText('阶段配置快照')).toBeTruthy();
    expect(screen.getByText('解析后的执行参数')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: /日\s*志/ }));
    expect(await screen.findByText(/building/)).toBeTruthy();
    expect(calls.some((call) => call.url.includes('/stages/stage-1/logs?afterSeq=1'))).toBe(true);
  });

  it('waits for the next log poll after catching up instead of immediately requesting another page', async () => {
    const base = answer;
    answer = async (url, init) => {
      if (url.includes('/logs?')) {
        return json({
          entries: [{ seq: 1, stream: 'STDOUT', text: 'caught-up' }],
          nextSeq: 2,
          done: false,
          truncated: false,
        });
      }
      return base(url, init);
    };
    const user = userEvent.setup();
    setHash('#/pipelines/runs/pipe-1/run-1');
    renderWith();

    await screen.findByText(/build-app/);
    await user.click(screen.getByRole('button', { name: /日\s*志/ }));
    expect(await screen.findByText(/caught-up/)).toBeTruthy();
    await act(async () => {
      await new Promise((resolve) => window.setTimeout(resolve, 100));
    });
    expect(calls.filter((call) => call.url.includes('/stages/stage-1/logs?'))).toHaveLength(1);
  });

  it('shows approval details and submits a configured approver decision', async () => {
    const user = userEvent.setup();
    setHash('#/pipelines/runs/pipe-1/run-1');
    answer = async (url) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url === '/api/v1/pipeline-runs/run-1') {
        return json({ ...RUN, status: 'PAUSED' });
      }
      if (url.endsWith('/stages')) {
        return json([
          {
            ...STAGE,
            status: 'WAITING_APPROVAL',
            approval: {
              id: 'approval-1',
              stageRunId: 'stage-1',
              status: 'PENDING',
              requestedAtEpochMillis: 1,
              deadlineAtEpochMillis: 2,
              approverIds: ['approver-1'],
              decidedAtEpochMillis: null,
              decidedBy: null,
              comment: null,
              votes: [
                {
                  approverId: 'approver-1',
                  decision: 'APPROVE',
                  comment: 'looks good',
                  decidedAtEpochMillis: 2,
                },
              ],
            },
          },
        ]);
      }
      if (url.endsWith('/artifacts')) return json([]);
      return json(RUN);
    };
    renderWith();

    expect(await screen.findByText(/审批状态/)).toBeTruthy();
    expect(screen.getByText(/approver-1: 批准/)).toBeTruthy();
    expect(screen.getByText(/审批票数/)).toBeTruthy();
    await user.click(screen.getByRole('button', { name: /批\s*准/ }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(dialog.querySelector('textarea') as HTMLTextAreaElement, {
      target: { value: 'approved for release' },
    });
    await user.click(dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement);
    await waitFor(() =>
      expect(
        calls.some(
          (call) => call.url.endsWith('/stages/stage-1/approve') && call.method === 'POST',
        ),
      ).toBe(true),
    );
  });

  it('returns keyboard focus to the row it came from', async () => {
    setHash('#/pipelines');
    renderWith();

    await screen.findByText('release');
    fireEvent.click(screen.getByRole('button', { name: /详\s*情/ }));
    await waitFor(() => expect(window.location.hash).toBe('#/pipelines/list/1/10/_/pipe-1'));

    fireEvent.click(screen.getByRole('button', { name: '流水线' }));
    await waitFor(() => expect(window.location.hash).toBe('#/pipelines/list/1/10/_'));

    await waitFor(() => {
      expect(document.activeElement).toBe(
        document.querySelector('[data-pipeline-return="pipe-1"]'),
      );
    });
  });

  it('restores list scroll and keeps detail history addressable', async () => {
    setHash('#/pipelines');
    renderWith();
    await screen.findByText('release');
    // The real shell owns `.lp-page`; this screen test mounts only the screen, so provide the scroll
    // container explicitly and assert the bookmark restores the value it captured.
    const scroller = document.createElement('div');
    scroller.className = 'lp-page lp-return-scroll-fixture';
    document.body.append(scroller);
    scroller.scrollTop = 320;

    fireEvent.click(screen.getByRole('button', { name: /详\s*情/ }));
    await waitFor(() => expect(window.location.hash).toBe('#/pipelines/list/1/10/_/pipe-1'));
    await waitFor(() =>
      expect(
        [...document.querySelectorAll('h2')].some((heading) => heading.textContent === 'release'),
      ).toBe(true),
    );

    fireEvent.click(screen.getByRole('button', { name: '流水线' }));
    await waitFor(() => expect(window.location.hash).toBe('#/pipelines/list/1/10/_'));
    await waitFor(() => expect(scroller.scrollTop).toBe(320));
    await waitFor(() =>
      expect(document.activeElement).toBe(
        document.querySelector('[data-pipeline-return="pipe-1"]'),
      ),
    );

    window.history.back();
    await waitFor(() => expect(window.location.hash).toBe('#/pipelines/list/1/10/_/pipe-1'));
    window.history.forward();
    await waitFor(() => expect(window.location.hash).toBe('#/pipelines/list/1/10/_'));
    await waitFor(() =>
      expect(document.querySelector('[data-pipeline-return="pipe-1"]')).not.toBeNull(),
    );
  });

  it('filters, pages, starts, copies, toggles and deletes definitions', {
    timeout: 30_000,
  }, async () => {
    const user = userEvent.setup();
    setHash('#/pipelines');
    renderWith();

    await screen.findByText('release');
    await user.type(screen.getByPlaceholderText('名称'), 'rel{Enter}');
    await waitFor(() => expect(calls.at(-1)?.url).toContain('name=rel'));

    await user.click((await screen.findAllByRole('button', { name: /运\s*行/ }))[0] as HTMLElement);
    await waitFor(() =>
      expect(calls.some((call) => call.url.endsWith('/runs') && call.method === 'POST')).toBe(true),
    );
    fireEvent.click(screen.getByRole('button', { name: '流水线' }));
    await waitFor(() => expect(window.location.hash).toBe('#/pipelines/list/1/10/rel/pipe-1'));
    fireEvent.click(screen.getByRole('button', { name: '流水线' }));
    await waitFor(() => expect(window.location.hash).toBe('#/pipelines/list/1/10/rel'));
    // Copy is a routine-but-occasional action, so it sits behind the row's 更多 menu rather than in the
    // row itself; delete stays directly visible because it is destructive.
    const more = (await screen.findAllByRole('button', { name: '更多' }))[0] as HTMLElement;
    await user.hover(more);
    fireEvent.click(await screen.findByRole('menuitem', { name: '复制' }));
    const copy = await waitFor(() => screen.getByDisplayValue('release-copy'));
    expect(window.location.hash).toBe('#/pipelines/list/1/10/rel');
    expect(screen.getByDisplayValue('rel')).toBeTruthy();
    expect(screen.getByRole('table').textContent).toContain('release');
    await user.clear(copy);
    await user.type(copy, 'release-copy');
    fireEvent.click(document.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement);
    await waitFor(() =>
      expect(calls.some((call) => call.url.endsWith('/copy') && call.method === 'POST')).toBe(true),
    );
    await waitFor(() =>
      expect(screen.getByRole('searchbox').getAttribute('placeholder')).toBe('名称'),
    );
    await waitFor(() =>
      expect(screen.getAllByRole('button', { name: '更多' }).length).toBeGreaterThan(0),
    );
    fireEvent.click(screen.getByRole('switch'));
    await waitFor(() => expect(calls.some((call) => call.method === 'PATCH')).toBe(true));

    // The list re-renders when the toggle lands, so the delete button is clicked again until the
    // confirmation it opens is on the page: a click that lands on the row as it is being replaced opens
    // nothing, and a test that stops at the first click is a test that passes only when the machine is
    // fast enough.
    await waitFor(async () => {
      fireEvent.click(screen.getByRole('button', { name: '删除' }));
      await screen.findByText(/删除「release」？/, undefined, { timeout: 500 });
    });
    const confirmation = screen.getByText(/删除「release」？/);
    fireEvent.click(
      within(confirmation.closest('.ant-popover') as HTMLElement).getByRole('button', {
        name: 'OK',
      }),
    );
    await waitFor(() => expect(calls.some((call) => call.method === 'DELETE')).toBe(true));
  });

  it('distinguishes a filtered empty page and clears the name filter', async () => {
    const user = userEvent.setup();
    const base = answer;
    answer = async (url, init) => {
      if (url.startsWith('/api/v1/pipelines?') && url.includes('name=missing')) {
        return json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
      }
      return base(url, init);
    };
    setHash('#/pipelines/list/1/10/missing');
    renderWith();

    expect(await screen.findByText(/没有名称包含「missing」的流水线/)).toBeTruthy();
    await user.click(screen.getByRole('button', { name: '清除筛选' }));
    await waitFor(() => expect(window.location.hash).toBe('#/pipelines/list/1/10/_'));
    await waitFor(() => expect(calls.some((call) => call.url.includes('name=missing'))).toBe(true));
  });

  it('shows the first-empty explanation without a create control when write is denied', async () => {
    answer = async (url) => {
      if (url.startsWith('/api/v1/pipelines?')) {
        return json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
      }
      return json({});
    };
    renderWith(['READ_PIPELINES', 'READ_PIPELINE_DETAILS']);

    expect(await screen.findByText('还没有流水线。新建一条后即可手动运行。')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /新建流水线/ })).toBeNull();
  });

  it('does not prefetch templates when the graph editor is disabled', async () => {
    const base = answer;
    let templateReads = 0;
    answer = async (url, init) => {
      if (url.startsWith('/api/v1/pipelines?')) {
        return json({
          records: [{ ...SUMMARY, graphEditorEnabled: false }],
          total: 1,
          size: 10,
          current: 1,
          pages: 1,
        });
      }
      if (url.startsWith('/api/v1/pipeline-templates?')) {
        templateReads += 1;
        return json({ records: [], total: 0, size: 200, current: 1, pages: 0 });
      }
      if (/\/api\/v1\/(build-configs|scripts|agents|alert-channels)\?/.test(url)) {
        return json({ records: [], total: 0, size: 200, current: 1, pages: 0 });
      }
      return base(url, init);
    };
    const user = userEvent.setup();
    setHash('#/pipelines');
    renderWith();

    await screen.findByText('release');
    await user.click(screen.getByRole('button', { name: /新建流水线/ }));
    await waitFor(() => {
      expect(
        calls.filter((call) =>
          /\/api\/v1\/(build-configs|scripts|agents|alert-channels)\?/.test(call.url),
        ),
      ).toHaveLength(4);
    });
    expect(templateReads).toBe(0);
  });

  it('creates a linear four-kind definition and normalizes its JSON maps', {
    timeout: 20_000,
  }, async () => {
    const user = userEvent.setup();
    setHash('#/pipelines');
    const base = answer;
    answer = async (url, init) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url === '/api/v1/pipelines' && calls.at(-1)?.method === 'POST') return json(DEFINITION);
      if (url.startsWith('/api/v1/pipelines?'))
        return json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
      if (url.startsWith('/api/v1/build-configs?'))
        return json({
          records: [
            {
              id: 'config-1',
              name: 'build-app',
              type: 'SHELL',
              repositoryId: 'repo-1',
              branch: 'main',
              buildCommand: 'make',
              dockerfile: null,
              imageTag: null,
              artifactPaths: ['dist'],
              retentionDays: 7,
              scheduleCron: null,
              newCommitOnly: false,
              updatedAtEpochMillis: 1,
            },
          ],
          total: 1,
          size: 200,
          current: 1,
          pages: 1,
        });
      if (url.startsWith('/api/v1/scripts?'))
        return json({
          records: [
            {
              id: 'script-1',
              name: 'smoke',
              description: '',
              body: 'true',
              kind: 'SHELL',
              defaultArgs: '',
              createdAtEpochMillis: 1,
              createdBy: 'owner',
              createdByName: 'Owner',
              updatedAtEpochMillis: 1,
              updatedBy: 'owner',
              updatedByName: 'Owner',
            },
          ],
          total: 1,
          size: 200,
          current: 1,
          pages: 1,
        });
      if (url.startsWith('/api/v1/agents?'))
        return json({
          records: [
            {
              id: 'agent-1',
              name: 'node-1',
              publicKeyFingerprint: 'aa:bb',
              agentVersion: '1.0.0',
              enrolledAtEpochMillis: 1,
              lastSeenAtEpochMillis: 1,
              revokedAtEpochMillis: null,
              versionMatches: true,
            },
          ],
          total: 1,
          size: 200,
          current: 1,
          pages: 1,
        });
      if (url.startsWith('/api/v1/alert-channels?'))
        return json({
          records: [
            {
              id: 'channel-1',
              name: 'ops',
              kind: 'WEBHOOK',
              provider: 'GENERIC',
              endpointHint: 'hooks.example.test',
              enabled: true,
              createdBy: 'owner',
              createdAtEpochMillis: 1,
              updatedBy: 'owner',
              updatedAtEpochMillis: 1,
            },
          ],
          total: 1,
          size: 200,
          current: 1,
          pages: 1,
        });
      return base(url, init);
    };
    renderWith();

    await screen.findByText('还没有流水线。新建一条后即可手动运行。');
    await user.click(screen.getByRole('button', { name: /新建流水线/ }));
    await waitFor(() =>
      expect(
        calls.filter((call) =>
          /\/api\/v1\/(build-configs|scripts|agents|alert-channels)\?/.test(call.url),
        ),
      ).toHaveLength(4),
    );
    await act(async () => {
      for (let i = 0; i < 10; i += 1) await Promise.resolve();
    });
    await pick(screen.getByRole('combobox', { name: '构建配置' }), 'build-app');
    const stageKey = screen.getByDisplayValue(/^stage-/);
    fireEvent.change(stageKey, { target: { value: 'build-app' } });
    fireEvent.change(screen.getByRole('spinbutton'), { target: { value: '120' } });
    await pick(screen.getByRole('combobox', { name: '失败策略' }), '继续执行');
    await user.click(screen.getByRole('button', { name: /添加阶段/ }));
    await waitFor(() => expect(screen.getAllByRole('combobox', { name: '类型' })).toHaveLength(2));
    await pick(screen.getAllByRole('combobox', { name: '类型' })[1] as HTMLElement, '脚本');
    await user.click(screen.getByRole('button', { name: /添加阶段/ }));
    await waitFor(() => expect(screen.getAllByRole('combobox', { name: '类型' })).toHaveLength(3));
    await pick(screen.getAllByRole('combobox', { name: '类型' })[2] as HTMLElement, '发布');
    await waitFor(() =>
      expect(screen.getByRole('combobox', { name: '上游构建阶段' })).toBeTruthy(),
    );
    await pick(screen.getByRole('combobox', { name: '上游构建阶段' }), 'build-app');
    await user.click(screen.getByRole('button', { name: /发布目标/ }));
    // The script stage above and the release target both answer to 机器; the target row is the last one.
    const targetAgent = screen.getAllByRole('combobox', { name: '机器' }).at(-1);
    await pick(targetAgent as HTMLElement, 'node-1');
    // The root is a selector over the machine's file roots now, so the value arrives as an option.
    await pick(await screen.findByRole('combobox', { name: '文件根' }), 'root-1');
    await user.type(screen.getByPlaceholderText('目标路径'), '/srv/app');
    await user.click(screen.getByRole('button', { name: /添加阶段/ }));
    await waitFor(() => expect(screen.getAllByRole('combobox', { name: '类型' })).toHaveLength(4));
    await pick(screen.getAllByRole('combobox', { name: '类型' })[3] as HTMLElement, '通知');

    const variables = screen.getAllByLabelText('变量（JSON）').at(-1) as HTMLTextAreaElement;
    fireEvent.change(variables, { target: { value: '{"version":"1.0"}' } });
    expect(variables.value).toBe('{"version":"1.0"}');
    const environment = screen.getByLabelText('环境变量（JSON）') as HTMLTextAreaElement;
    fireEvent.change(environment, { target: { value: '[]' } });
    fireEvent.change(environment, { target: { value: '{"MODE":"prod"}' } });
    expect(environment.value).toBe('{"MODE":"prod"}');
    fireEvent.click(document.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement);

    await waitFor(() =>
      expect(calls.some((call) => call.url === '/api/v1/pipelines' && call.method === 'POST')).toBe(
        true,
      ),
    );
    const fetchMock = fetch as unknown as ReturnType<typeof vi.fn>;
    const request = fetchMock.mock.calls.find(
      (call) => call[0] === '/api/v1/pipelines' && call[1]?.method === 'POST',
    );
    const body = JSON.parse(String(request?.[1]?.body)) as {
      name: string;
      stages: Array<{ kind: string; config: Record<string, unknown> }>;
    };
    expect(body.stages.map((stage) => stage.kind)).toEqual([
      'BUILD',
      'SCRIPT',
      'RELEASE',
      'NOTIFY',
    ]);
    expect(body.stages[3]?.config.variables).toEqual({ version: '1.0' });
  });

  it('shows local validation errors before a write leaves the editor', {
    timeout: 15_000,
  }, async () => {
    const user = userEvent.setup();
    setHash('#/pipelines');
    answer = async (url) =>
      url === '/api/v1/csrf'
        ? json({ token: 'csrf', headerName: 'X-CSRF' })
        : json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
    renderWith();

    await screen.findByText('还没有流水线。新建一条后即可手动运行。');
    await user.click(screen.getByRole('button', { name: /新建流水线/ }));
    fireEvent.click(document.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement);
    expect((await screen.findByRole('alert')).textContent).toContain('构建配置');
    expect(calls.some((call) => call.url === '/api/v1/pipelines' && call.method === 'POST')).toBe(
      false,
    );
  });

  it('asks before throwing away an unsaved pipeline draft', async () => {
    const user = userEvent.setup();
    setHash('#/pipelines');
    answer = async (url) =>
      url === '/api/v1/csrf'
        ? json({ token: 'csrf', headerName: 'X-CSRF' })
        : json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
    renderWith();

    await screen.findByText('还没有流水线。新建一条后即可手动运行。');
    await user.click(screen.getByRole('button', { name: /新建流水线/ }));
    const name = (await screen.findByLabelText('名称')) as HTMLInputElement;
    await user.clear(name);
    await user.type(name, 'unsaved-pipeline');
    await waitFor(() => expect(name.value).toBe('unsaved-pipeline'));

    const cancel = () =>
      document.querySelector('.ant-modal-footer .ant-btn:not(.ant-btn-primary)') as HTMLElement;
    const modalOpen = () => document.querySelector('.ant-modal-footer .ant-btn-primary') !== null;

    fireEvent.click(cancel());
    fireEvent.click(await screen.findByRole('button', { name: '再想想' }));
    Modal.destroyAll();
    expect(modalOpen()).toBe(true);

    fireEvent.click(cancel());
    fireEvent.click(await screen.findByRole('button', { name: '丢弃修改' }));
    await waitFor(() => expect(modalOpen()).toBe(false));
  });

  it('collapses matrix instances and retries a selected instance with its key', async () => {
    const user = userEvent.setup();
    setHash('#/pipelines/runs/pipe-1/run-1');
    answer = async (url) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.endsWith('/retry')) {
        return json({ runId: 'run-1', stageRunId: 'stage-instance', attempt: 2 }, 202);
      }
      if (url.endsWith('/stages')) {
        return json([
          {
            ...STAGE,
            stageRunId: 'stage-parent',
            status: 'FAILED',
            endedAtEpochMillis: 2,
          },
          {
            ...STAGE,
            stageRunId: 'stage-instance',
            parentStageRunId: 'stage-parent',
            instanceKey: 'instance-linux',
            instanceIndex: 0,
            matrixValuesJson: JSON.stringify({ matrix: { os: 'linux' }, repeatIndex: 1 }),
            status: 'FAILED',
            endedAtEpochMillis: 2,
          },
        ]);
      }
      if (url.endsWith('/artifacts')) return json([]);
      return json({ ...RUN, status: 'FAILED' });
    };
    renderWith();

    expect(await screen.findByText(/实例 \(1\)/)).toBeTruthy();
    await user.click(screen.getByText(/实例 \(1\)/));
    expect(await screen.findByText(/实例 #0 · os=linux · repeat=1/)).toBeTruthy();
    const retryButtons = screen.getAllByRole('button', { name: '重试阶段' });
    await user.click(retryButtons[1] as HTMLElement);

    await waitFor(() =>
      expect(
        calls.some(
          (call) => call.url.endsWith('/stages/stage-instance/retry') && call.method === 'POST',
        ),
      ).toBe(true),
    );
    const retryCall = calls.find((call) => call.url.endsWith('/stages/stage-instance/retry'));
    expect(retryCall?.url).toContain('/stages/stage-instance/retry');
    expect(JSON.parse(retryCall?.body ?? '{}').instanceKey).toBe('instance-linux');
  });

  it('posts a cancellation and refreshes the run', async () => {
    const user = userEvent.setup();
    setHash('#/pipelines/runs/pipe-1/run-1');
    answer = async (url) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.endsWith('/cancel'))
        return json({
          outcome: 'ACCEPTED',
          runId: 'run-1',
          status: 'RUNNING',
          cancelRequestedAtEpochMillis: 3,
        });
      if (url.endsWith('/stages')) return json([STAGE]);
      if (url.endsWith('/artifacts')) return json([]);
      if (url.startsWith('/api/v1/pipeline-runs/')) return json(RUN);
      return json([]);
    };
    renderWith();

    await screen.findByText(/build-app/);
    await user.click(screen.getByRole('button', { name: /取\s*消/ }));
    // Cancelling a run interrupts its stages, so the console asks first.
    const pop = await waitFor(() => {
      const element = document.querySelector('.ant-popconfirm');
      expect(element).not.toBeNull();
      return element as HTMLElement;
    });
    fireEvent.click(within(pop).getByRole('button', { name: /取消运行/ }));
    await waitFor(() =>
      expect(calls.some((call) => call.url.endsWith('/cancel') && call.method === 'POST')).toBe(
        true,
      ),
    );
  });

  it('distinguishes an unconfirmed cancel from a failed acknowledgement time', async () => {
    setHash('#/pipelines/runs/pipe-1/run-1');
    answer = async (url) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.endsWith('/stages'))
        return json([
          { ...STAGE, stageRunId: 'stage-waiting', cancelRequestedAtEpochMillis: 3 },
          {
            ...STAGE,
            stageRunId: 'stage-failed',
            cancelRequestedAtEpochMillis: 3,
            cancelAckResult: 'UNREACHABLE',
            cancelAckAtEpochMillis: 4,
          },
        ]);
      if (url.endsWith('/artifacts')) return json([]);
      if (url.startsWith('/api/v1/pipeline-runs/')) return json(RUN);
      return json([]);
    };
    renderWith();

    expect(await screen.findByText(/取消确认: 未确认/)).toBeTruthy();
    expect(screen.getByText(/取消确认: 无法连接/).textContent).toContain('取消确认时间:');
  });

  it('shows abnormal and notification outcomes, then downloads an artifact', async () => {
    const user = userEvent.setup();
    setHash('#/pipelines/runs/pipe-1/run-1');
    answer = async (url) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.endsWith('/stages'))
        return json([
          {
            ...STAGE,
            status: 'ABNORMAL',
            reason: 'CANCEL_ACK_TIMEOUT',
            errorCode: 'ACK_TIMEOUT',
            errorMessage: 'no exit',
            releaseBatchId: 'batch-1',
            notificationDeliveryId: 'delivery-1',
            notificationStatus: 'DEAD',
            notificationLastError: 'channel down',
          },
          {
            ...STAGE,
            stageRunId: 'stage-2',
            stageKey: 'notify',
            status: 'SUCCEEDED',
            buildRunId: null,
            configJson: '{"scriptId":"script-1"}',
          },
          {
            ...STAGE,
            stageRunId: 'stage-script',
            stageKey: 'script',
            status: 'SUCCEEDED',
            buildRunId: null,
            releaseBatchId: null,
            scriptRunId: 'script-run-1',
            notificationDeliveryId: null,
            notificationStatus: null,
          },
        ]);
      if (url.endsWith('/artifacts'))
        return json([{ id: 'artifact-1', buildNo: 7, status: 'AVAILABLE', totalBytes: 4 }]);
      if (url.includes('/manifest?'))
        return json({
          entries: [{ name: 'app.jar', kind: 'FILE', sizeBytes: 4 }],
          nextAfterPath: null,
          hasMore: false,
        });
      if (url.includes('/download?')) return new Response('jar');
      if (url.startsWith('/api/v1/pipeline-runs/'))
        return json({
          ...RUN,
          status: 'ABNORMAL',
          errorCode: 'CANCEL_ACK_TIMEOUT',
          endedAtEpochMillis: 3,
          definitionSnapshot: {
            ...RUN.definitionSnapshot,
            stages: [
              ...RUN.definitionSnapshot.stages,
              {
                stageKey: 'script',
                kind: 'SCRIPT',
                positionIndex: 1,
                configVersion: 1,
                config: { scriptId: 'script-1' },
                failurePolicy: 'STOP',
                runIf: 'ON_SUCCESS',
                timeoutSeconds: 60,
                enabled: true,
              },
            ],
          },
        });
      return json([]);
    };
    renderWith(['READ_PIPELINE_DETAILS']);

    expect(await screen.findByText('异常关闭，未能确认后台已停止')).toBeTruthy();
    expect(screen.getByText('发布批次: batch-1').closest('a')?.getAttribute('href')).toBe(
      '#/builds/configs/config-1/release/batch-1',
    );
    expect(screen.getByText('脚本运行: script-run-1').closest('a')?.getAttribute('href')).toBe(
      '#/scripts/script-1/history/script-run-1',
    );
    expect(screen.getByText('通知投递: delivery-1')).toBeTruthy();
    expect(screen.getByText('channel down')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: /文\s*件\s*清\s*单/ }));
    expect(await screen.findByText('app.jar')).toBeTruthy();
    const download = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:pipeline');
    const revoke = vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {});
    await user.click(screen.getByRole('button', { name: /下\s*载/ }));
    await waitFor(() => expect(download).toHaveBeenCalledOnce());
    expect(revoke).toHaveBeenCalledWith('blob:pipeline');
  });

  it('keeps a failed detail read next to the pipeline instead of the shell slot', {
    timeout: 15_000,
  }, async () => {
    setHash('#/pipelines');
    const reporter = vi.fn();
    render(
      <AntApp>
        <PermissionProvider tenant="t-1" loader={async () => PERMISSIVE}>
          <FailureReporterProvider report={reporter}>
            <PipelinesScreen />
          </FailureReporterProvider>
        </PermissionProvider>
      </AntApp>,
    );
    expect(await screen.findByText('release')).toBeTruthy();
    answer = async (url) =>
      url === '/api/v1/csrf'
        ? json({ token: 'csrf', headerName: 'X-CSRF' })
        : json({ error: 'not found', code: 'NOT_FOUND' }, 404);
    fireEvent.click(screen.getByRole('button', { name: /详\s*情/ }));
    expect(await screen.findByText('对象不存在')).toBeTruthy();
    expect(screen.getByRole('button', { name: /重\s*试/ })).toBeTruthy();
  });
});

/**
 * Open the select's dropdown and pick the option whose text is exactly `label`. antd opens a dropdown on a
 * mousedown of its selector, not on a change of the search input, so a change alone leaves nothing open to
 * click. The dropdown is portalled away from its select, and in jsdom an opened dropdown is never closed
 * again, so the option is resolved by exact text across every open dropdown.
 */
async function pick(select: HTMLElement, label: string) {
  const box = select.closest('.ant-select-selector') ?? select;
  fireEvent.mouseDown(box);
  const visible = [
    ...document.querySelectorAll<HTMLElement>(
      '.ant-select-dropdown:not(.ant-select-dropdown-hidden)',
    ),
  ];
  const hits = visible.flatMap((dropdown) =>
    [...dropdown.querySelectorAll<HTMLElement>('.ant-select-item-option')]
      .filter((option) => option.textContent === label)
      .map((option) => option as HTMLElement),
  );
  const [hit] = hits;
  if (hit === undefined) {
    throw new Error(`option ${label} is in no open dropdown`);
  }
  if (hits.length > 1) {
    throw new Error(`option ${label} is ambiguous across ${hits.length} open dropdowns`);
  }
  fireEvent.click(hit);
}
