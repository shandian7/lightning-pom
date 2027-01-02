// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntApp } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { IpGeoStatusView } from '../../api/api';
import { GeoDataCard } from './GeoDataCard';

const IMPORTED: IpGeoStatusView = {
  source: 'MANUAL',
  fileName: 'ranges.csv',
  rowCount: 12,
  sizeBytes: 4096,
  revision: 'abc',
  updatedBy: 'admin',
  updatedAtEpochMillis: 5,
  autoUpdateConfigured: false,
  autoUpdateUrl: '',
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

let handler: (url: string, init?: RequestInit) => Promise<Response>;

beforeEach(() => {
  handler = async () => json({ ...IMPORTED, revision: null });
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) => handler(url, init)),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function renderCard() {
  return render(
    <AntApp>
      <GeoDataCard />
    </AntApp>,
  );
}

function fileInput(): HTMLInputElement {
  const input = document.querySelector('input[type="file"]');
  if (input === null) {
    throw new Error('the upload control is missing');
  }
  return input as HTMLInputElement;
}

describe('the geo dataset card', () => {
  it('says the dataset is absent and keeps refresh disabled until a URL is configured', async () => {
    renderCard();
    expect(await screen.findByText(/尚未导入数据集/)).toBeTruthy();
    expect(screen.getByRole('button', { name: '立即刷新' }).hasAttribute('disabled')).toBe(true);
  });

  it('shows the loaded dataset and enables refresh once the update address is set', async () => {
    handler = async () =>
      json({
        ...IMPORTED,
        autoUpdateConfigured: true,
        autoUpdateUrl: 'https://example.com/ranges.csv',
      });
    renderCard();

    expect(await screen.findByText('ranges.csv')).toBeTruthy();
    expect(screen.getByText('手动导入')).toBeTruthy();
    expect(screen.getByRole('button', { name: '立即刷新' }).hasAttribute('disabled')).toBe(false);
  });

  it('imports the chosen file through the manual route', async () => {
    const calls: string[] = [];
    handler = async (url, init) => {
      calls.push(`${init?.method ?? 'GET'} ${url}`);
      if (url === '/api/v1/csrf') {
        return json({ token: 't', headerName: 'X-CSRF-TOKEN', parameterName: '_csrf' });
      }
      return json(IMPORTED);
    };
    renderCard();

    const file = new File(['1.0.0.0,1.0.0.255,CN,浙江,杭州'], 'ranges.csv', { type: 'text/csv' });
    fireEvent.change(fileInput(), { target: { files: [file] } });

    await waitFor(() => expect(calls).toContain('POST /api/v1/ip-geo/import'));
    expect(await screen.findByText(/归属地数据已更新/)).toBeTruthy();
  });

  it('reports a refused import instead of claiming success', async () => {
    handler = async (url) => {
      if (url === '/api/v1/csrf') {
        return json({ token: 't', headerName: 'X-CSRF-TOKEN', parameterName: '_csrf' });
      }
      return json({ error: 'bad csv' }, 400);
    };
    renderCard();

    const file = new File(['not-a-range'], 'broken.csv', { type: 'text/csv' });
    fireEvent.change(fileInput(), { target: { files: [file] } });

    expect(await screen.findByText(/bad csv|失败|出错了/i)).toBeTruthy();
  });

  it('shows a remote dataset as coming from the update address', async () => {
    handler = async () =>
      json({
        ...IMPORTED,
        source: 'REMOTE',
        autoUpdateConfigured: true,
        autoUpdateUrl: 'https://example.com/r.csv',
      });
    renderCard();

    // "自动更新" names both the origin row's value and the auto-update setting, so it appears more than once.
    expect((await screen.findAllByText('自动更新')).length).toBeGreaterThan(1);
    expect(screen.getByText(/example\.com\/r\.csv/)).toBeTruthy();
  });
});
