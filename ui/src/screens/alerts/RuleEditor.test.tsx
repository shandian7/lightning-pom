// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntApp, Modal } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { RuleEditor } from './RuleEditor';
import type { AlertRuleView } from '../../api/api';

const RULE: AlertRuleView = {
  id: 'rule-1',
  name: 'agents stale',
  type: 'AGENT_STALE',
  severity: 'WARNING',
  enabled: true,
  params: { staleMinutes: 15 },
  repeatMinutes: 60,
  resolveAfterClean: 2,
  notifyOnResolve: true,
  silentUntilEpochMillis: null,
  ownerUserIds: ['owner-1'],
  channelIds: ['channel-1'],
  createdBy: 'operator',
  createdAtEpochMillis: 1,
  updatedBy: 'operator',
  updatedAtEpochMillis: 1,
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function reporter() {
  const slots = new Map<string, ReturnType<typeof vi.fn<(answer: Failure | null) => void>>>();
  const report: Reporter = (owner) => {
    let write = slots.get(owner);
    if (write === undefined) {
      write = vi.fn<(answer: Failure | null) => void>();
      slots.set(owner, write);
    }
    return write;
  };
  return { report, slots };
}

function renderEditor(
  props: Partial<Parameters<typeof RuleEditor>[0]> = {},
  report: Reporter = () => () => {},
) {
  const onClose = props.onClose ?? vi.fn();
  const onSaved = props.onSaved ?? vi.fn();
  const view = render(
    <AntApp>
      <FailureReporterProvider report={report}>
        <RuleEditor
          open
          editing={RULE}
          channels={[{ id: 'channel-1', name: 'ops' } as never]}
          onClose={onClose}
          onSaved={onSaved}
          {...props}
        />
      </FailureReporterProvider>
    </AntApp>,
  );
  return { ...view, onClose, onSaved };
}

beforeEach(() => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string | URL, init?: RequestInit) => {
      if (String(url) === '/api/v1/csrf') {
        return json({ token: 't1', headerName: 'X-CSRF' });
      }
      if (String(url).startsWith('/api/v1/tenants/members')) {
        return json({
          records: [
            {
              id: 'owner-1',
              loginName: 'alice',
              displayName: 'Alice',
              roles: ['ADMIN'],
              status: 'ACTIVE',
              passwordChangeRequired: false,
              mfaEnrolled: false,
            },
            {
              id: 'owner-2',
              loginName: 'bob',
              displayName: 'Bob',
              roles: ['OPERATOR'],
              status: 'ACTIVE',
              passwordChangeRequired: false,
              mfaEnrolled: false,
            },
          ],
          total: 2,
          size: 20,
          current: 1,
          pages: 1,
        });
      }
      if (init?.method === 'PUT' || init?.method === 'POST') {
        return json({ error: 'version moved', code: 'CONFLICT' }, 409);
      }
      return json({});
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  window.location.hash = '';
});

describe('RuleEditor write failures', () => {
  it('shows a refused save in the drawer, keeps the draft, and does not close', async () => {
    const { report, slots } = reporter();
    const onClose = vi.fn();
    const onSaved = vi.fn();
    renderEditor({ onClose, onSaved }, report);

    const name = (await screen.findByLabelText('名称')) as HTMLInputElement;
    await waitFor(() => expect(name.value).toBe('agents stale'));
    expect(await screen.findByText('Alice')).toBeTruthy();
    fireEvent.change(name, { target: { value: 'agents stale unsaved' } });

    fireEvent.click(screen.getByRole('button', { name: /保\s*存/ }));

    expect(await screen.findByText('这个对象在你读取之后被人改过，刷新后再试')).toBeTruthy();
    expect(screen.getByDisplayValue('agents stale unsaved')).toBeTruthy();
    expect(screen.getByText('Alice')).toBeTruthy();
    expect(onClose).not.toHaveBeenCalled();
    expect(onSaved).not.toHaveBeenCalled();
    expect(slots.get('alerts.rule')?.mock.calls.every(([answer]) => answer === null)).toBe(true);
  });

  it('leaves session-level failures with the shell instead of duplicating them locally', async () => {
    const { report, slots } = reporter();
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL) => {
        if (String(url) === '/api/v1/csrf') {
          return json({ token: 't1', headerName: 'X-CSRF' });
        }
        return json({ error: 'sign in again', code: 'NOT_SIGNED_IN' }, 401);
      }),
    );
    renderEditor({}, report);

    fireEvent.click(await screen.findByRole('button', { name: /保\s*存/ }));

    await waitFor(() =>
      expect(slots.get('alerts.rule')?.mock.calls.some(([answer]) => answer !== null)).toBe(true),
    );
    expect(document.querySelector('.lp-failure')).toBeNull();
  });
});

describe('RuleEditor dirty close', () => {
  it('does not confirm closing an untouched edit', async () => {
    const onClose = vi.fn();
    renderEditor({ onClose });
    const name = (await screen.findByLabelText('名称')) as HTMLInputElement;
    await waitFor(() => expect(name.value).toBe('agents stale'));

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));

    expect(onClose).toHaveBeenCalledTimes(1);
    expect(screen.queryByText('这份编辑还没有保存')).toBeNull();
  });

  it('asks before discarding a draft and closes only after confirmation', async () => {
    const onClose = vi.fn();
    renderEditor({ onClose });
    const name = (await screen.findByLabelText('名称')) as HTMLInputElement;
    await waitFor(() => expect(name.value).toBe('agents stale'));
    fireEvent.change(name, { target: { value: 'changed' } });

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    expect((await screen.findAllByText('这份编辑还没有保存')).length).toBeGreaterThan(0);
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.click(await screen.findByRole('button', { name: '再想想' }));
    Modal.destroyAll();
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    fireEvent.click(await screen.findByRole('button', { name: '丢弃修改' }));
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  });
});
