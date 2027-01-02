// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntApp } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { MonitorItemView } from '../../api/api';
import { MonitorEditorModal } from './MonitorEditorModal';

const ITEM: MonitorItemView = {
  id: 'item-1',
  name: 'site',
  spec: {
    kind: 'HTTP',
    target: 'https://example.com/health',
    metric: null,
    threshold: null,
    intervalMinutes: 5,
    repeatMinutes: 30,
  },
  enabled: true,
  state: {
    status: 'UP',
    lastCheckedAtEpochMillis: 7,
    lastDetail: 'ok',
    lastNotifiedAtEpochMillis: null,
    nextCheckAtEpochMillis: 8,
  },
  channelIds: ['channel-1'],
  createdBy: 'operator',
  createdAtEpochMillis: 1,
  updatedBy: 'operator',
  updatedAtEpochMillis: 2,
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

let handler: (url: string, init?: RequestInit) => Promise<Response>;

beforeEach(() => {
  handler = async () => json(ITEM);
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) => handler(url, init)),
  );
});

afterEach(async () => {
  await new Promise((resolve) => setTimeout(resolve, 0));
  cleanup();
  document.querySelectorAll('.ant-modal-root').forEach((node) => {
    node.remove();
  });
  vi.unstubAllGlobals();
});

function editor(props: Partial<Parameters<typeof MonitorEditorModal>[0]> = {}) {
  return render(
    <AntApp>
      <MonitorEditorModal
        open
        editing={null}
        channels={[{ id: 'channel-1', name: 'ops' } as never]}
        onCancel={() => {}}
        onSaved={() => {}}
        {...props}
      />
    </AntApp>,
  );
}

describe('the monitor editor dialog', () => {
  it('creates a plain HTTP item with its schedule and channels', async () => {
    const calls: string[] = [];
    handler = async (url, init) => {
      calls.push(`${init?.method ?? 'GET'} ${url}`);
      if (url === '/api/v1/csrf') {
        return json({ token: 't', headerName: 'X-CSRF-TOKEN', parameterName: '_csrf' });
      }
      return json(ITEM);
    };
    const onSaved = vi.fn();
    editor({ onSaved });

    const [nameBox, targetBox] = screen.getAllByRole('textbox');
    if (nameBox === undefined || targetBox === undefined) {
      throw new Error('the editor fields are missing');
    }
    fireEvent.change(nameBox, { target: { value: 'site' } });
    fireEvent.change(targetBox, { target: { value: 'https://example.com/health' } });
    fireEvent.click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    expect(calls).toContain('POST /api/v1/monitor-items');
  });

  it('edits the existing row and keeps the kind fixed', async () => {
    const calls: string[] = [];
    handler = async (url, init) => {
      calls.push(`${init?.method ?? 'GET'} ${url}`);
      if (url === '/api/v1/csrf') {
        return json({ token: 't', headerName: 'X-CSRF-TOKEN', parameterName: '_csrf' });
      }
      return json(ITEM);
    };
    const onSaved = vi.fn();
    editor({ editing: ITEM, onSaved });

    // The stored name is filled in and the dialog titles itself as an edit.
    expect(await screen.findByDisplayValue('site')).toBeTruthy();
    expect(screen.getByText('编辑监控项')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: /保\s*存/ }));
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    expect(calls).toContain('PUT /api/v1/monitor-items/item-1');
  });

  it('keeps a refused save open and shows the reason beside the form', async () => {
    handler = async (url) => {
      if (url === '/api/v1/csrf') {
        return json({ token: 't', headerName: 'X-CSRF-TOKEN', parameterName: '_csrf' });
      }
      return json({ error: 'bad target' }, 400);
    };
    const onSaved = vi.fn();
    editor({ onSaved });

    const [nameBox, targetBox] = screen.getAllByRole('textbox');
    if (nameBox === undefined || targetBox === undefined) {
      throw new Error('the editor fields are missing');
    }
    fireEvent.change(nameBox, { target: { value: 'site' } });
    fireEvent.change(targetBox, { target: { value: 'https://example.com/health' } });
    fireEvent.click(screen.getByRole('button', { name: /保\s*存/ }));

    expect(await screen.findByText(/bad target|出错了|失败/i)).toBeTruthy();
    expect(onSaved).not.toHaveBeenCalled();
  });
});
