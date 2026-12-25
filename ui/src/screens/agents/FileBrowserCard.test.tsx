// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { FileBrowserCard } from './FileBrowserCard';
import type { Agent } from '../../api/api';

const AGENT: Agent = {
  id: 'agent-1',
  name: 'edge-1',
  publicKeyFingerprint: 'SHA-256:abc',
  agentVersion: '1.0.0',
  enrolledAtEpochMillis: Date.parse('2026-11-18T00:00:00Z'),
  lastSeenAtEpochMillis: Date.parse('2026-11-18T00:01:00Z'),
  revokedAtEpochMillis: null,
  versionMatches: true,
};

type Handler = (url: string, init?: RequestInit) => Promise<Response>;
let handler: Handler;

beforeEach(() => {
  handler = async () => new Response('{}', { status: 404 });
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) => handler(url, init)),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('the agent file browser', () => {
  it('loads the roots and lists the first directory', async () => {
    handler = async (url) => {
      if (url === '/api/v1/agents/agent-1/files/roots') {
        return new Response(
          JSON.stringify([
            {
              name: 'files',
              path: 'files',
              directory: true,
              sizeBytes: 0,
              modifiedAtEpochMillis: 0,
            },
          ]),
          { status: 200 },
        );
      }
      if (url.startsWith('/api/v1/agents/agent-1/files/browse')) {
        return new Response(
          JSON.stringify([
            {
              name: 'hello.txt',
              path: 'hello.txt',
              directory: false,
              sizeBytes: 5,
              modifiedAtEpochMillis: 1,
            },
          ]),
          { status: 200 },
        );
      }
      return new Response('{}', { status: 404 });
    };

    render(
      <FailureReporterProvider report={() => vi.fn()}>
        <FileBrowserCard agent={AGENT} />
      </FailureReporterProvider>,
    );
    expect((await screen.findAllByText('files')).length).toBeGreaterThan(0);
    expect(await screen.findByText('hello.txt')).toBeTruthy();
  });

  it('opens a directory on its first page even when the previous one was left on its last', async () => {
    const file = (name: string, path: string) => ({
      name,
      path,
      directory: false,
      sizeBytes: 5,
      modifiedAtEpochMillis: 1,
    });
    const browse = (path: string) => {
      const entries =
        path === ''
          ? [
              {
                name: 'dirA',
                path: 'dirA',
                directory: true,
                sizeBytes: 0,
                modifiedAtEpochMillis: 0,
              },
            ]
          : path === 'dirA'
            ? [
                ...Array.from({ length: 10 }, (_, index) =>
                  file(
                    `f${String(index).padStart(2, '0')}.txt`,
                    `dirA/f${String(index).padStart(2, '0')}.txt`,
                  ),
                ),
                {
                  name: 'sub',
                  path: 'dirA/sub',
                  directory: true,
                  sizeBytes: 0,
                  modifiedAtEpochMillis: 0,
                },
              ]
            : Array.from({ length: 11 }, (_, index) =>
                file(
                  `g${String(index).padStart(2, '0')}.txt`,
                  `dirA/sub/g${String(index).padStart(2, '0')}.txt`,
                ),
              );
      return new Response(JSON.stringify(entries), { status: 200 });
    };
    handler = async (url) => {
      if (url === '/api/v1/agents/agent-1/files/roots') {
        return new Response(
          JSON.stringify([
            {
              name: 'files',
              path: 'files',
              directory: true,
              sizeBytes: 0,
              modifiedAtEpochMillis: 0,
            },
          ]),
          { status: 200 },
        );
      }
      if (url.startsWith('/api/v1/agents/agent-1/files/browse')) {
        return browse(new URL(url, 'http://localhost').searchParams.get('path') ?? '');
      }
      return new Response('{}', { status: 404 });
    };

    render(
      <FailureReporterProvider report={() => vi.fn()}>
        <FileBrowserCard agent={AGENT} />
      </FailureReporterProvider>,
    );
    await userEvent.setup().click(await screen.findByRole('button', { name: 'dirA/' }));
    await screen.findByText('f00.txt');

    const secondPage = document.querySelector('.ant-pagination-item-2 a');
    if (secondPage === null) {
      throw new Error('the directory did not paginate');
    }
    await userEvent.setup().click(secondPage);
    await screen.findByText('sub/');
    await userEvent.setup().click(screen.getByRole('button', { name: 'sub/' }));

    await screen.findByText('g00.txt');
    expect(screen.queryByText('g10.txt')).toBeNull();
    expect(document.querySelector('.ant-pagination-item-active')?.textContent).toBe('1');
  });

  it('keeps a refused root read beside the table and re-reads on retry', async () => {
    let rootsReads = 0;
    handler = async (url) => {
      if (url === '/api/v1/agents/agent-1/files/roots') {
        rootsReads += 1;
        return rootsReads === 1
          ? new Response(JSON.stringify({ error: 'boom', code: 'INTERNAL_ERROR' }), {
              status: 503,
            })
          : new Response(
              JSON.stringify([
                {
                  name: 'files',
                  path: 'files',
                  directory: true,
                  sizeBytes: 0,
                  modifiedAtEpochMillis: 0,
                },
              ]),
              { status: 200 },
            );
      }
      if (url.startsWith('/api/v1/agents/agent-1/files/browse')) {
        return new Response(
          JSON.stringify([
            {
              name: 'hello.txt',
              path: 'hello.txt',
              directory: false,
              sizeBytes: 5,
              modifiedAtEpochMillis: 1,
            },
          ]),
          { status: 200 },
        );
      }
      return new Response('{}', { status: 404 });
    };
    const slot = vi.fn();

    render(
      <FailureReporterProvider report={() => slot}>
        <FileBrowserCard agent={AGENT} />
      </FailureReporterProvider>,
    );

    await waitFor(() => expect(document.querySelector('.lp-inline-failures')).not.toBeNull());
    expect(slot.mock.calls.some(([answer]) => answer !== null)).toBe(false);

    await userEvent.setup().click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByText('hello.txt')).toBeTruthy();
    expect(rootsReads).toBeGreaterThan(1);
  });

  it('says so when the agent cut the directory at its window', async () => {
    handler = async (url) => {
      if (url === '/api/v1/agents/agent-1/files/roots') {
        return new Response(
          JSON.stringify([
            {
              name: 'files',
              path: 'files',
              directory: true,
              sizeBytes: 0,
              modifiedAtEpochMillis: 0,
            },
          ]),
          { status: 200 },
        );
      }
      if (url.startsWith('/api/v1/agents/agent-1/files/browse')) {
        return new Response(
          JSON.stringify([
            {
              name: 'hello.txt',
              path: 'hello.txt',
              directory: false,
              sizeBytes: 5,
              modifiedAtEpochMillis: 1,
            },
          ]),
          { status: 200, headers: { 'X-LightningPom-Truncated': 'true' } },
        );
      }
      return new Response('{}', { status: 404 });
    };

    render(
      <FailureReporterProvider report={() => vi.fn()}>
        <FileBrowserCard agent={AGENT} />
      </FailureReporterProvider>,
    );
    expect(await screen.findByText('hello.txt')).toBeTruthy();
    expect(
      await screen.findByText(
        '该目录的文件超过列表窗口上限，只显示了一部分；可换到更窄的路径再看。',
      ),
    ).toBeTruthy();
  });
});
