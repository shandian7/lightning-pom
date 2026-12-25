// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { NewDirModal, RenameModal } from './EntryModals';
import type { AssetFileEntry } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { App as AntApp } from 'antd';
import { FailureReporterProvider } from '../../components/FailureReporter';

const report: Reporter = () => vi.fn();
const ENTRY: AssetFileEntry = {
  name: 'hello.txt',
  type: 'FILE',
  size: 6,
  mtimeEpochMillis: 1,
  mode: '0644',
  owner: 'ops',
  group: 'ops',
  link: null,
  editable: true,
};

afterEach(() => {
  cleanup();
  document.querySelectorAll('.ant-modal-root').forEach((node) => {
    node.remove();
  });
  window.location.hash = '';
});

describe('asset entry draft protection', () => {
  it('asks before discarding a new directory name', async () => {
    const onClose = vi.fn();
    render(
      <AntApp>
        <FailureReporterProvider report={report}>
          <NewDirModal assetId="a-1" directory="/" open onClose={onClose} onCreated={vi.fn()} />
        </FailureReporterProvider>
      </AntApp>,
    );
    fireEvent.change(screen.getByPlaceholderText('目录名'), { target: { value: 'dist' } });
    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));

    expect((await screen.findAllByText('这份编辑还没有保存')).length).toBeGreaterThan(0);
    await userEvent.click(await screen.findByRole('button', { name: '再想想' }));
    expect(screen.getByDisplayValue('dist')).toBeTruthy();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('does not confirm a rename whose name is unchanged', async () => {
    const onClose = vi.fn();
    render(
      <AntApp>
        <FailureReporterProvider report={report}>
          <RenameModal
            assetId="a-1"
            directory="/"
            entry={ENTRY}
            onClose={onClose}
            onRenamed={vi.fn()}
          />
        </FailureReporterProvider>
      </AntApp>,
    );
    await screen.findByDisplayValue('hello.txt');
    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(screen.queryByText('这份编辑还没有保存')).toBeNull();
  });
});
