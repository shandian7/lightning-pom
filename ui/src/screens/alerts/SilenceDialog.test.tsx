// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntApp, Modal } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useState } from 'react';
import type { AlertRuleView, Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { SilenceDialog } from './SilenceDialog';

const RULE = {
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
} satisfies AlertRuleView;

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

type DialogProps = Partial<Parameters<typeof SilenceDialog>[0]>;

function Harness(props: { initialProps: DialogProps; onClose: () => void; onSaved: () => void }) {
  const [rule, setRule] = useState<AlertRuleView | null>(RULE);
  return (
    <SilenceDialog
      {...props.initialProps}
      rule={rule}
      onClose={() => {
        props.onClose();
        setRule(null);
      }}
      onSaved={() => {
        props.onSaved();
        setRule(null);
      }}
    />
  );
}

function renderDialog(props: DialogProps = {}, report: Reporter = () => () => {}) {
  const onClose = props.onClose ?? vi.fn();
  const onSaved = props.onSaved ?? vi.fn();
  const view = render(
    <AntApp>
      <FailureReporterProvider report={report}>
        <Harness initialProps={props} onClose={onClose} onSaved={onSaved} />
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
      if (init?.method === 'POST') {
        return json({ error: 'conflict', code: 'CONFLICT' }, 409);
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

describe('SilenceDialog local failure', () => {
  it('shows a refused silence save in the modal and preserves the entered instant', async () => {
    const { report, slots } = reporter();
    const onClose = vi.fn();
    const onSaved = vi.fn();
    renderDialog({ onClose, onSaved }, report);

    const input = screen.getByPlaceholderText('2026-11-17T08:00:00Z');
    fireEvent.change(input, { target: { value: 'not-a-time' } });
    fireEvent.click(screen.getByRole('button', { name: /保\s*存/ }));

    expect(await screen.findByText('静默截止时间无法识别，请输入合法时间。')).toBeTruthy();
    expect(screen.getByDisplayValue('not-a-time')).toBeTruthy();
    expect(onClose).not.toHaveBeenCalled();
    expect(onSaved).not.toHaveBeenCalled();
    expect(slots.get('alerts.silence')?.mock.calls.every(([answer]) => answer === null)).toBe(true);
  });
});

describe('SilenceDialog dirty close', () => {
  it('closes an unchanged silence dialog directly', () => {
    const onClose = vi.fn();
    renderDialog({ onClose });

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));

    expect(onClose).toHaveBeenCalledTimes(1);
    expect(screen.queryByText('这份编辑还没有保存')).toBeNull();
  });

  it('asks before discarding a changed deadline and closes after confirmation', async () => {
    const onClose = vi.fn();
    renderDialog({ onClose });
    const input = screen.getByPlaceholderText('2026-11-17T08:00:00Z');
    fireEvent.change(input, { target: { value: '2026-12-05T08:00:00Z' } });

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    expect((await screen.findAllByText('这份编辑还没有保存')).length).toBeGreaterThan(0);
    expect(onClose).not.toHaveBeenCalled();
    const keepEditing = await screen.findAllByRole('button', { name: '再想想' });
    Modal.destroyAll();
    fireEvent.click(keepEditing.at(-1) as HTMLButtonElement);
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.getByDisplayValue('2026-12-05T08:00:00Z')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    const discard = await screen.findAllByRole('button', { name: '丢弃修改' });
    fireEvent.click(discard.at(-1) as HTMLButtonElement);
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  });
});
