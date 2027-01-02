// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { App as AntApp } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { MonitorItemView } from '../../api/api';
import { MonitorHistoryModal } from './MonitorHistoryModal';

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

let handler: (url: string) => Promise<Response>;

beforeEach(() => {
  handler = async () => json({ records: [] });
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => handler(url)),
  );
});

afterEach(() => {
  cleanup();
  document.querySelectorAll('.ant-modal-root').forEach((node) => {
    node.remove();
  });
  vi.unstubAllGlobals();
});

function open(item: MonitorItemView | null) {
  return render(
    <AntApp>
      <MonitorHistoryModal
        item={item}
        channels={[{ id: 'channel-1', name: 'ops' } as never]}
        onClose={() => {}}
      />
    </AntApp>,
  );
}

describe('the check history dialog', () => {
  it('stays empty when no item is chosen', () => {
    const { container } = open(null);
    expect(container.textContent ?? '').not.toContain('检测历史');
  });

  it('renders the trend, the readings and the notification log', async () => {
    handler = async (url) => {
      if (url.includes('/checks')) {
        return json({
          records: [
            {
              id: 'c-2',
              checkedAtEpochMillis: 9,
              status: 'DOWN',
              value: 404,
              message: 'HTTP 404',
              durationMillis: 12,
            },
            {
              id: 'c-1',
              checkedAtEpochMillis: 8,
              status: 'UP',
              value: 20,
              message: 'HTTP 200',
              durationMillis: 9,
            },
          ],
        });
      }
      if (url.includes('/notifications')) {
        return json({
          records: [
            {
              id: 'n-1',
              channelId: 'channel-1',
              kind: 'DOWN',
              status: 'SENT',
              attempts: 1,
              lastError: null,
              createdAtEpochMillis: 10,
              sentAtEpochMillis: 11,
            },
          ],
        });
      }
      return json({ records: [] });
    };
    open(ITEM);

    expect(await screen.findByText('HTTP 404')).toBeTruthy();
    expect(screen.getByText('异常通知')).toBeTruthy();
    // The legend sits above the plot (its "检测值" tag and the history column share the words);
    // both readings carry a numeric point, so the polyline is drawn.
    expect(screen.getAllByText('检测值').length).toBeGreaterThan(1);
    expect(document.querySelector('svg polyline')).toBeTruthy();
    await waitFor(() => expect(screen.getByText('已发送')).toBeTruthy());
  });

  it('survives a refused history read without breaking the dialog', async () => {
    handler = async (url) => {
      if (url.includes('/checks')) {
        return json({ error: 'no such route' }, 404);
      }
      return json({ records: [] });
    };
    open(ITEM);

    expect(await screen.findByText(/该监控项暂无带数值的检测记录/)).toBeTruthy();
    expect(await screen.findByText('还没有通知记录')).toBeTruthy();
  });

  it('shows an empty notification slot rather than an error', async () => {
    open(ITEM);
    expect(await screen.findByText('还没有通知记录')).toBeTruthy();
  });
});
