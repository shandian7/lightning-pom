// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { SystemScreen } from './System';
import type { Reporter } from '../components/FailureAlert';
import { App as AntApp } from 'antd';
import { FailureReporterProvider } from '../components/FailureReporter';

const BACKUP = {
  id: 'b1',
  formatVersion: 1,
  createdAtEpochMillis: Date.parse('2026-11-17T00:00:00Z'),
  sizeBytes: 1234,
  sha256: 'a'.repeat(64),
  status: 'READY',
  createdBy: 'admin',
  note: 'manual',
};

const CERT = {
  id: 'c1',
  name: 'tls',
  purpose: 'TLS',
  notBefore: '2026-01-01T00:00:00Z',
  notAfter: '2027-01-01T00:00:00Z',
  fingerprint: 'b'.repeat(64),
  expiry: 'VALID',
  certificatePem: '-----BEGIN CERTIFICATE-----',
  enabled: true,
  createdBy: 'admin',
  createdAtEpochMillis: Date.parse('2026-11-17T00:00:00Z'),
};

const write = vi.fn();
const report: Reporter = () => write;

function json(body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  });
}

const calls: { url: string; method: string }[] = [];

beforeEach(() => {
  calls.length = 0;
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string | URL, init?: RequestInit) => {
      const text = String(url);
      const method = init?.method ?? 'GET';
      calls.push({ url: text, method });
      if (text.endsWith('/csrf')) {
        return Promise.resolve(json({ token: 't', headerName: 'X-CSRF-TOKEN' }));
      }
      if (text.endsWith('/system/info')) {
        return Promise.resolve(json({ version: '1.0.0', database: 'SQLite', instance: 'test' }));
      }
      if (text.endsWith('/system/config')) {
        if (init?.method === 'PUT') {
          return Promise.resolve(json({ 'site.name': 'Ops', 'site.base-url': '' }));
        }
        return Promise.resolve(json({ 'site.name': 'LightningPom', 'site.base-url': '' }));
      }
      if (text.endsWith('/system/backups/b1/restore') && method === 'POST') {
        return Promise.resolve(json({ id: 'b1', restartRequired: true }));
      }
      if (text.endsWith('/system/backups/b1') && method === 'DELETE') {
        return Promise.resolve(new Response(null, { status: 204 }));
      }
      if (text.endsWith('/system/backups')) {
        return Promise.resolve(json([BACKUP]));
      }
      if (text.endsWith('/system/certificates/c1') && method === 'DELETE') {
        return Promise.resolve(new Response(null, { status: 204 }));
      }
      if (text.endsWith('/system/certificates')) {
        return Promise.resolve(json([CERT]));
      }
      if (text.endsWith('/system/upgrades')) {
        return Promise.resolve(json([]));
      }
      throw new Error(`unrouted fetch: ${text}`);
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  // The tab is a hash segment now; jsdom keeps it across a file, so a test that opened one
  // tab would otherwise leave the next one starting there.
  window.location.hash = '';
  // Modal.info is imperative and appends to the body, so cleanup() does not take it with it.
  document.querySelectorAll('.ant-modal-root').forEach((el) => {
    el.remove();
  });
});

describe('the system screen', () => {
  it('shows the installation identity and the backup/certificate inventories', async () => {
    render(
      <AntApp>
        <FailureReporterProvider report={report}>
          <SystemScreen />
        </FailureReporterProvider>
      </AntApp>,
    );

    await screen.findByText('1234 B');
    fireEvent.click(screen.getByRole('tab', { name: '信息与配置' }));
    await screen.findByText('1.0.0');

    fireEvent.click(screen.getByRole('tab', { name: '证书' }));
    await screen.findByText('tls');
    expect(screen.getByText('VALID')).toBeTruthy();
  });

  it('keeps the backup inventory when only the certificate read fails', async () => {
    const fetchMock = fetch as unknown as ReturnType<typeof vi.fn>;
    const base = fetchMock.getMockImplementation() as
      | ((url: string | URL, init?: RequestInit) => Promise<Response>)
      | undefined;
    if (base === undefined) {
      throw new Error('the system test has no base fetch route');
    }
    fetchMock.mockImplementation((url: string | URL, init?: RequestInit) => {
      const text = String(url);
      if (text.endsWith('/system/certificates')) {
        return Promise.resolve(
          new Response(
            JSON.stringify({
              error: 'lightningpom.system.certificate-key is not configured',
              code: 'SYSTEM_CERTIFICATE_UNAVAILABLE',
            }),
            { status: 503, headers: { 'Content-Type': 'application/json' } },
          ),
        );
      }
      return base(url, init);
    });

    render(
      <AntApp>
        <FailureReporterProvider report={report}>
          <SystemScreen />
        </FailureReporterProvider>
      </AntApp>,
    );

    // The backup read succeeded, so its row stays on screen even though the certificate read did not.
    await screen.findByText('1234 B');
    expect(screen.queryByText('证书存储不可用')).toBeNull();

    fireEvent.click(screen.getByRole('tab', { name: '证书' }));
    await screen.findByText('证书存储不可用');
    expect(screen.getByText(/系统未配置证书加密密钥/)).toBeTruthy();
    expect(screen.getByRole('button', { name: /重\s*试/ })).toBeTruthy();
    expect(screen.getByText('证书列表读取失败，见上方说明')).toBeTruthy();
  });

  it('saves the typed settings', async () => {
    render(
      <AntApp>
        <FailureReporterProvider report={report}>
          <SystemScreen />
        </FailureReporterProvider>
      </AntApp>,
    );
    await screen.findByText('1234 B');
    fireEvent.click(screen.getByRole('tab', { name: '信息与配置' }));
    await screen.findByText('1.0.0');
    const input = await screen.findByLabelText('站点名称');
    fireEvent.change(input, { target: { value: 'Ops' } });
    fireEvent.click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => {
      const fetchMock = fetch as unknown as ReturnType<typeof vi.fn>;
      const put = fetchMock.mock.calls.find(
        (call) => String(call[0]).endsWith('/system/config') && call[1]?.method === 'PUT',
      );
      expect(put).toBeDefined();
      // "a PUT happened" is not the behaviour: the typed site name has to be the body, under the
      // config form's `values` envelope.
      expect(JSON.parse(String(put?.[1]?.body))).toMatchObject({
        values: { 'site.name': 'Ops' },
      });
    });
  });
});

describe('the dangerous system writes', () => {
  async function openConfirm(label: string | RegExp) {
    const pop = await waitFor(() => {
      const el = document.querySelector('.ant-popconfirm');
      expect(el).not.toBeNull();
      return el as HTMLElement;
    });
    return waitFor(() => {
      const el = within(pop).queryByRole('button', { name: label });
      expect(el).not.toBeNull();
      return el as HTMLElement;
    });
  }

  it('restores a backup only after the confirm is clicked', async () => {
    const user = userEvent.setup();
    render(
      <AntApp>
        <FailureReporterProvider report={report}>
          <SystemScreen />
        </FailureReporterProvider>
      </AntApp>,
    );
    await screen.findByText('1234 B');

    const restore = () =>
      calls.find(
        (call) => call.url.endsWith('/system/backups/b1/restore') && call.method === 'POST',
      );
    expect(restore()).toBeUndefined();

    // antd inserts a space between two Chinese characters in a button label: match `恢 复`.
    const restoreButton = screen.getAllByRole('button', { name: /恢\s*复/ })[0];
    if (restoreButton === undefined) {
      throw new Error('the restore action is missing from the backup table');
    }
    await user.click(restoreButton);
    const confirm = await openConfirm(/恢\s*复/);
    // Opening the confirm is not the dangerous act; the request must wait for the click.
    expect(restore()).toBeUndefined();

    await user.click(confirm);
    await waitFor(() => expect(restore()).toBeDefined());
  });

  it('deletes a backup only after the confirm is clicked', async () => {
    const user = userEvent.setup();
    render(
      <AntApp>
        <FailureReporterProvider report={report}>
          <SystemScreen />
        </FailureReporterProvider>
      </AntApp>,
    );
    await screen.findByText('1234 B');

    const remove = () =>
      calls.find((call) => call.url.endsWith('/system/backups/b1') && call.method === 'DELETE');
    expect(remove()).toBeUndefined();

    await user.click(screen.getByRole('button', { name: /删\s*除/ }));
    const confirm = await openConfirm(/删\s*除/);
    expect(remove()).toBeUndefined();

    await user.click(confirm);
    await waitFor(() => expect(remove()).toBeDefined());
  });

  it('deletes a certificate only after the confirm is clicked', async () => {
    const user = userEvent.setup();
    render(
      <AntApp>
        <FailureReporterProvider report={report}>
          <SystemScreen />
        </FailureReporterProvider>
      </AntApp>,
    );
    await screen.findByText('1234 B');
    fireEvent.click(screen.getByRole('tab', { name: '证书' }));
    await screen.findByText('tls');

    const remove = () =>
      calls.find(
        (call) => call.url.endsWith('/system/certificates/c1') && call.method === 'DELETE',
      );
    expect(remove()).toBeUndefined();

    await user.click(screen.getByRole('button', { name: /删\s*除/ }));
    const confirm = await openConfirm(/删\s*除/);
    expect(remove()).toBeUndefined();

    await user.click(confirm);
    await waitFor(() => expect(remove()).toBeDefined());
  });
});
