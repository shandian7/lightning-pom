// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntApp, Modal } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AlertChannelView, Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { ChannelEditor } from './ChannelEditor';

const CHANNEL: AlertChannelView = {
  id: 'channel-1',
  name: 'ops webhook',
  kind: 'WEBHOOK',
  provider: 'GENERIC',
  endpointHint: 'hooks.example.com',
  enabled: true,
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
  props: Partial<Parameters<typeof ChannelEditor>[0]> = {},
  report: Reporter = () => () => {},
) {
  const onClose = props.onClose ?? vi.fn();
  const onSaved = props.onSaved ?? vi.fn();
  const view = render(
    <AntApp>
      <FailureReporterProvider report={report}>
        <ChannelEditor open editing={CHANNEL} onClose={onClose} onSaved={onSaved} {...props} />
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
      if (init?.method === 'PUT' || init?.method === 'POST') {
        return json({ error: 'repository rejected', code: 'CONFLICT' }, 409);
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

describe('ChannelEditor write failures', () => {
  it('shows a refused save locally and keeps the URL and secret draft', async () => {
    const { report, slots } = reporter();
    const onClose = vi.fn();
    const onSaved = vi.fn();
    renderEditor({ onClose, onSaved }, report);

    const name = (await screen.findByLabelText('名称')) as HTMLInputElement;
    await waitFor(() => expect(name.value).toBe('ops webhook'));
    fireEvent.change(name, { target: { value: 'ops webhook changed' } });
    fireEvent.change(screen.getByLabelText('Webhook URL'), {
      target: { value: 'https://hooks.example.com/new' },
    });
    fireEvent.change(screen.getByLabelText('签名 secret'), {
      target: { value: 's3cret-draft' },
    });

    fireEvent.click(screen.getByRole('button', { name: /保\s*存/ }));

    expect(await screen.findByText('这个对象在你读取之后被人改过，刷新后再试')).toBeTruthy();
    expect(screen.getByDisplayValue('ops webhook changed')).toBeTruthy();
    expect(screen.getByDisplayValue('https://hooks.example.com/new')).toBeTruthy();
    expect(screen.getByDisplayValue('s3cret-draft')).toBeTruthy();
    expect(onClose).not.toHaveBeenCalled();
    expect(onSaved).not.toHaveBeenCalled();
    expect(slots.get('alerts.channel')?.mock.calls.every(([answer]) => answer === null)).toBe(true);
  });
});

describe('ChannelEditor dirty close', () => {
  it('does not treat the blank write-only secret fields as a dirty edit', async () => {
    const onClose = vi.fn();
    renderEditor({ onClose });
    const name = (await screen.findByLabelText('名称')) as HTMLInputElement;
    await waitFor(() => expect(name.value).toBe('ops webhook'));

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));

    expect(onClose).toHaveBeenCalledTimes(1);
    expect(screen.queryByText('这份编辑还没有保存')).toBeNull();
  });

  it('asks before discarding a changed channel and stays open on review', async () => {
    const onClose = vi.fn();
    renderEditor({ onClose });
    const name = (await screen.findByLabelText('名称')) as HTMLInputElement;
    await waitFor(() => expect(name.value).toBe('ops webhook'));
    fireEvent.change(name, { target: { value: 'changed channel' } });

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
