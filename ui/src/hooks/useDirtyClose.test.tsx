// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App as AntApp } from 'antd';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { useDirtyClose } from './useDirtyClose';

function Editor(props: { dirty: boolean; onClose: () => void }) {
  const requestClose = useDirtyClose(props.dirty, props.onClose);
  return (
    <button type="button" onClick={requestClose}>
      close-editor
    </button>
  );
}

function renderEditor(dirty: boolean, onClose = vi.fn()) {
  return {
    onClose,
    ...render(
      <AntApp>
        <Editor key={String(dirty)} dirty={dirty} onClose={onClose} />
      </AntApp>,
    ),
  };
}

afterEach(async () => {
  // Modal.confirm leaves motion/destroy work scheduled after its OK/Cancel callback. Flush one timer turn
  // while jsdom is still mounted so React's scheduler cannot wake up in a destroyed test environment.
  await new Promise((resolve) => setTimeout(resolve, 0));
  cleanup();
  document.querySelectorAll('.ant-modal-root').forEach((node) => {
    node.remove();
  });
  window.history.replaceState(null, '', '#/current');
});

describe('useDirtyClose', () => {
  it('closes a clean editor without a confirmation', () => {
    const { onClose } = renderEditor(false);
    fireEvent.click(screen.getByRole('button', { name: 'close-editor' }));
    expect(onClose).toHaveBeenCalledOnce();
    expect(screen.queryByText('这份编辑还没有保存')).toBeNull();
  });

  it('keeps editing after cancel and closes once after discard', { timeout: 20_000 }, async () => {
    const { onClose } = renderEditor(true);
    expect(await screen.findByRole('button', { name: 'close-editor' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'close-editor' }));
    expect(await screen.findByRole('dialog')).toBeTruthy();
    fireEvent.click(await screen.findByRole('button', { name: '再想想' }));
    await waitFor(() => expect(onClose).not.toHaveBeenCalled());

    fireEvent.click(screen.getByRole('button', { name: 'close-editor' }));
    await screen.findAllByRole('dialog');
    const discard = document.querySelector(
      '.ant-modal-confirm-btns .ant-btn-primary',
    ) as HTMLButtonElement;
    fireEvent.click(discard);
    await waitFor(() => expect(onClose).toHaveBeenCalledOnce());
  });

  it('restores the old hash when navigation is cancelled and replays it after discard', {
    timeout: 20_000,
  }, async () => {
    const onClose = vi.fn();
    renderEditor(true, onClose);
    window.history.replaceState(null, '', '#/current');

    window.location.hash = '/target';
    await screen.findByRole('dialog');
    await waitFor(() => expect(window.location.hash).toBe('#/current'));
    fireEvent.click(await screen.findByRole('button', { name: '再想想' }));
    await waitFor(() => expect(onClose).not.toHaveBeenCalled());
    expect(window.location.hash).toBe('#/current');

    window.location.hash = '/target';
    fireEvent.click(await screen.findByRole('button', { name: '丢弃修改' }));
    await waitFor(() => expect(onClose).toHaveBeenCalledOnce());
    await waitFor(() => expect(window.location.hash).toBe('#/target'));
  });
});
