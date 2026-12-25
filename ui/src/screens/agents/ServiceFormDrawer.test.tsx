// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { App as AntApp } from 'antd';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ServiceFormDrawer } from './ServiceFormDrawer';

afterEach(() => {
  cleanup();
  document.querySelectorAll('.ant-modal-root').forEach((node) => {
    node.remove();
  });
  window.location.hash = '';
});

function renderDrawer(onSave = vi.fn(async () => false), onClose = vi.fn()) {
  const view = render(
    <AntApp>
      <ServiceFormDrawer open service={null} onClose={onClose} onSave={onSave} />
    </AntApp>,
  );
  return { ...view, onSave, onClose };
}

describe('ServiceFormDrawer', () => {
  it('asks before discarding a partial create draft', async () => {
    const onClose = vi.fn();
    renderDrawer(
      vi.fn(async () => true),
      onClose,
    );
    const name = await screen.findByLabelText('名称');
    await screen.findByText('FILE');
    await userEvent.type(name, 'worker');
    await userEvent.click(screen.getByRole('button', { name: /取\s*消/ }));

    expect((await screen.findAllByText('这份编辑还没有保存')).length).toBeGreaterThan(0);
    await userEvent.click(await screen.findByRole('button', { name: '再想想' }));
    expect(screen.getByDisplayValue('worker')).toBeTruthy();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('closes an untouched create drawer without a confirmation', async () => {
    const onClose = vi.fn();
    renderDrawer(
      vi.fn(async () => true),
      onClose,
    );
    await screen.findByLabelText('名称');
    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(screen.queryByText('这份编辑还没有保存')).toBeNull();
  });
});
