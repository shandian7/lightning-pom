// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AcceptInviteCard } from './AcceptInviteCard';

/**
 * The invitation's own sign-in card: one form, and the only screen where the secret in the URL becomes an
 * account. What it can get wrong on its own is submitting a password the person cannot reproduce.
 */
afterEach(cleanup);

describe('accepting an invitation', () => {
  it('refuses a confirmation that does not match before calling the server', async () => {
    const user = userEvent.setup();
    const onAccept = vi.fn(async () => 'failed' as const);

    render(
      <AcceptInviteCard
        code="secret-code-abcdef"
        busy={false}
        onAccept={onAccept}
        onCancel={vi.fn()}
      />,
    );

    await user.type(screen.getByLabelText('设置口令'), 'a-long-password');
    await user.type(screen.getByLabelText('再输一次'), 'a-different-one');
    await user.click(screen.getByRole('button', { name: '接受并登录' }));

    await screen.findByText('两次输入的口令不一样');
    expect(onAccept).not.toHaveBeenCalled();
  });

  it('refuses a password the control plane would reject for being too short', async () => {
    const user = userEvent.setup();
    const onAccept = vi.fn(async () => 'failed' as const);

    render(
      <AcceptInviteCard
        code="secret-code-abcdef"
        busy={false}
        onAccept={onAccept}
        onCancel={vi.fn()}
      />,
    );

    await user.type(screen.getByLabelText('设置口令'), 'too-short');
    await user.type(screen.getByLabelText('再输一次'), 'too-short');
    await user.click(screen.getByRole('button', { name: '接受并登录' }));

    await screen.findByText('口令至少 12 个字符');
    expect(onAccept).not.toHaveBeenCalled();
  });

  it('hands the password to the caller once both fields agree', async () => {
    const user = userEvent.setup();
    const onAccept = vi.fn(async () => 'signedIn' as const);

    render(
      <AcceptInviteCard
        code="secret-code-abcdef"
        busy={false}
        onAccept={onAccept}
        onCancel={vi.fn()}
      />,
    );

    await user.type(screen.getByLabelText('设置口令'), 'a-long-password');
    await user.type(screen.getByLabelText('再输一次'), 'a-long-password');
    await user.click(screen.getByRole('button', { name: '接受并登录' }));

    expect(onAccept).toHaveBeenCalledWith('a-long-password');
  });

  it('shows only a prefix of the secret and offers a way back', async () => {
    const user = userEvent.setup();
    const onCancel = vi.fn();

    render(
      <AcceptInviteCard
        code="secret-code-abcdef"
        busy={false}
        onAccept={vi.fn()}
        onCancel={onCancel}
      />,
    );

    expect(screen.getByText('secret-code-…')).toBeTruthy();
    expect(screen.queryByText('secret-code-abcdef')).toBeNull();
    await user.click(screen.getByRole('button', { name: '返回登录' }));
    expect(onCancel).toHaveBeenCalled();
  });
});
