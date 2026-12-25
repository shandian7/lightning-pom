// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntApp, Modal } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { BuildConfigView, Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { ConfigDrawer } from './ConfigDrawer';

const CONFIG: BuildConfigView = {
  id: 'cfg-1',
  name: 'widget',
  type: 'SHELL',
  repositoryId: 'repo-1',
  branch: 'main',
  buildCommand: 'mvn -B package',
  dockerfile: null,
  imageTag: null,
  artifactPaths: ['target/app.jar'],
  retentionDays: 14,
  scheduleCron: null,
  newCommitOnly: false,
  updatedAtEpochMillis: 1_700_000_000_000,
};

const REPOSITORY = {
  id: 'repo-1',
  kind: 'GIT' as const,
  url: 'https://git.example.com/acme/widget.git',
  svnUrl: null,
  username: 'ops',
  svnUsername: null,
  svnTrustAnchor: null,
  svnDepth: null,
  createdBy: 'u-1',
  createdAtEpochMillis: 1,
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

function renderDrawer(
  props: Partial<Parameters<typeof ConfigDrawer>[0]> = {},
  report: Reporter = () => () => {},
) {
  const onClose = props.onClose ?? vi.fn();
  const onSaved = props.onSaved ?? vi.fn();
  const view = render(
    <AntApp>
      <FailureReporterProvider report={report}>
        <ConfigDrawer
          config={CONFIG}
          repositories={[REPOSITORY]}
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

describe('ConfigDrawer local write failure', () => {
  it('keeps the drawer and edited command visible after a refused save', async () => {
    const { report, slots } = reporter();
    const onClose = vi.fn();
    const onSaved = vi.fn();
    renderDrawer({ onClose, onSaved }, report);

    const name = (await screen.findByLabelText('名称')) as HTMLInputElement;
    await waitFor(() => expect(name.value).toBe('widget'));
    const command = screen.getByLabelText('构建命令') as HTMLTextAreaElement;
    fireEvent.change(command, { target: { value: 'mvn -B verify' } });

    fireEvent.click(screen.getByRole('button', { name: /保\s*存/ }));

    expect(await screen.findByText('这个对象在你读取之后被人改过，刷新后再试')).toBeTruthy();
    expect(screen.getByDisplayValue('mvn -B verify')).toBeTruthy();
    expect(onClose).not.toHaveBeenCalled();
    expect(onSaved).not.toHaveBeenCalled();
    expect(slots.get('build-config-write')?.mock.calls.every(([answer]) => answer === null)).toBe(
      true,
    );
  });
});

describe('ConfigDrawer dirty close', () => {
  it('closes an untouched edit without a discard prompt', async () => {
    const onClose = vi.fn();
    renderDrawer({ onClose });
    const name = (await screen.findByLabelText('名称')) as HTMLInputElement;
    await waitFor(() => expect(name.value).toBe('widget'));

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));

    expect(onClose).toHaveBeenCalledTimes(1);
    expect(screen.queryByText('这份编辑还没有保存')).toBeNull();
  });

  it('asks before discarding a draft and closes after confirmation', async () => {
    const onClose = vi.fn();
    renderDrawer({ onClose });
    const name = (await screen.findByLabelText('名称')) as HTMLInputElement;
    await waitFor(() => expect(name.value).toBe('widget'));
    fireEvent.change(name, { target: { value: 'widget changed' } });

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    expect((await screen.findAllByText('这份编辑还没有保存')).length).toBeGreaterThan(0);
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.click(await screen.findByRole('button', { name: '再想想' }));
    expect(onClose).not.toHaveBeenCalled();
    Modal.destroyAll();

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    fireEvent.click(await screen.findByRole('button', { name: '丢弃修改' }));
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  });
});
