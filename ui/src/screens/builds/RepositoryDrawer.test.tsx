// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntApp, Modal } from 'antd';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { RepositoryDrawer } from './RepositoryDrawer';

function renderDrawer(onClose = vi.fn()) {
  const onCreate = vi.fn();
  const view = render(
    <AntApp>
      <RepositoryDrawer open busy={null} onClose={onClose} onCreate={onCreate} />
    </AntApp>,
  );
  return { ...view, onClose, onCreate };
}

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  window.location.hash = '';
});

describe('RepositoryDrawer dirty close', () => {
  it('closes the untouched new-repository form without confirming', async () => {
    const onClose = vi.fn();
    renderDrawer(onClose);
    const url = (await screen.findByLabelText('地址')) as HTMLInputElement;
    await waitFor(() => expect(url.value).toBe(''));

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));

    expect(onClose).toHaveBeenCalledTimes(1);
    expect(screen.queryByText('这份编辑还没有保存')).toBeNull();
  });

  it('asks before discarding entered credentials and keeps them when reviewing', async () => {
    const onClose = vi.fn();
    renderDrawer(onClose);
    const url = await screen.findByLabelText('地址');
    fireEvent.change(url, {
      target: { value: 'https://git.example.com/acme/widget.git' },
    });
    fireEvent.change(screen.getByLabelText('用户名'), { target: { value: 'ops' } });
    fireEvent.change(screen.getByLabelText('口令'), { target: { value: 's3cret' } });

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    expect((await screen.findAllByText('这份编辑还没有保存')).length).toBeGreaterThan(0);
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.click(await screen.findByRole('button', { name: '再想想' }));
    Modal.destroyAll();
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.getByDisplayValue('https://git.example.com/acme/widget.git')).toBeTruthy();
    expect(screen.getByDisplayValue('s3cret')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    fireEvent.click(await screen.findByRole('button', { name: '丢弃修改' }));
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  });
});
