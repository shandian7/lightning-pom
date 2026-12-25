// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';
import { GrantAll } from '../test/permissions';
import { RegistriesScreen } from './Registries';

/**
 * The registries page: a row is created from the form and the secret never comes back. The page is the
 * tenant's registry list, so it renders without a machine and without a Docker card around it.
 */

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status });
}

beforeEach(() => {
  vi.stubGlobal('fetch', vi.fn());
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('the registries page', () => {
  it('keeps a refused list read on the page and retries it there', async () => {
    let refused = true;
    let reads = 0;
    vi.mocked(fetch).mockImplementation((async (url: string, init?: RequestInit) => {
      if (
        String(url).startsWith('/api/v1/docker-registries') &&
        (init?.method ?? 'GET') === 'GET'
      ) {
        reads += 1;
        if (refused) {
          refused = false;
          return json({ error: 'principal may not READ_REGISTRIES', code: 'FORBIDDEN' }, 403);
        }
        return json({
          records: [
            {
              id: 'r-1',
              host: 'registry.example.com',
              username: 'ops',
              createdBy: 'admin',
              createdByName: 'Ann Admin',
              createdAtEpochMillis: Date.parse('2026-11-13T00:00:00.000Z'),
            },
          ],
          total: 1,
          size: 20,
          current: 1,
          pages: 1,
        });
      }
      return json([]);
    }) as typeof fetch);
    const write = vi.fn();
    const report: Reporter = () => write;

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <RegistriesScreen />
        </FailureReporterProvider>
      </GrantAll>,
    );

    expect(await screen.findByText('这个账号在当前租户里做不了这件事')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    await screen.findByText('registry.example.com');
    expect(reads).toBe(2);
    expect(screen.queryByText('这个账号在当前租户里做不了这件事')).toBeNull();
  });

  it('creates a row and never shows the secret back', async () => {
    // The list read is stateful on purpose: the row appears only after the create happened, so the
    // assertion below says the page re-read rather than that the text was always there.
    const created: object[] = [];
    const calls: { method: string; url: string; body: unknown }[] = [];
    vi.mocked(fetch).mockImplementation((async (url: string, init?: RequestInit) => {
      const method = init?.method ?? 'GET';
      calls.push({ method, url: String(url), body: init?.body });
      if (String(url).startsWith('/api/v1/docker-registries') && method === 'GET') {
        return json({
          records: [
            {
              id: 'r-1',
              host: 'registry.example.com',
              username: 'ops',
              createdBy: 'admin',
              createdByName: 'Ann Admin',
              createdAtEpochMillis: Date.parse('2026-11-13T00:00:00.000Z'),
            },
            ...created,
          ],
          total: 1 + created.length,
          size: 20,
          current: 1,
          pages: 1,
        });
      }
      if (String(url) === '/api/v1/docker-registries' && method === 'POST') {
        created.push({
          id: 'r-2',
          host: 'harbor.internal',
          username: 'ci',
          createdBy: 'admin',
          createdByName: 'Ann Admin',
          createdAtEpochMillis: Date.parse('2026-11-13T00:00:00.000Z'),
        });
        return json(
          {
            id: 'r-2',
            host: 'harbor.internal',
            username: 'ci',
            createdBy: 'admin',
            createdByName: 'Ann Admin',
            createdAtEpochMillis: Date.parse('2026-11-13T00:00:00.000Z'),
          },
          201,
        );
      }
      return json([]);
    }) as typeof fetch);
    const report: Reporter = () => vi.fn();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <RegistriesScreen />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('registry.example.com');
    const hostInput = screen.getAllByPlaceholderText('host')[0];
    if (hostInput === undefined) {
      throw new Error('the host field is not rendered');
    }
    fireEvent.change(hostInput, { target: { value: 'harbor.internal' } });
    fireEvent.change(screen.getByPlaceholderText('用户名'), { target: { value: 'ci' } });
    fireEvent.change(screen.getByPlaceholderText('secret'), { target: { value: 's3cret' } });
    fireEvent.click(await screen.findByRole('button', { name: /建\s*一\s*行/ }));
    await screen.findByText('harbor.internal');
    const body = calls.find(
      (call) => call.method === 'POST' && call.url === '/api/v1/docker-registries',
    )?.body;
    expect(body).toEqual(
      JSON.stringify({ host: 'harbor.internal', username: 'ci', secret: 's3cret' }),
    );
    expect(screen.queryByText('s3cret')).toBeNull();
  });
});
