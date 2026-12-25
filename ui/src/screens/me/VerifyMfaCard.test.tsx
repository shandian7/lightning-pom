// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { VerifyMfaCard, type VerifyOutcome } from './VerifyMfaCard';

afterEach(cleanup);

describe('the OIDC second-factor card', () => {
  it('submits the code and keeps a wrong one on the card with a sentence', async () => {
    const onVerify = vi
      .fn<(code: string) => Promise<VerifyOutcome>>()
      .mockResolvedValueOnce('invalid')
      .mockResolvedValueOnce('replayed');
    render(<VerifyMfaCard busy={false} onVerify={onVerify} onSignOut={vi.fn()} />);

    const user = userEvent.setup();
    const input = document.querySelector('#code');
    if (!(input instanceof HTMLInputElement)) {
      expect.fail('the verification card did not render its input');
    }
    await user.type(input, '000000');
    await user.click(screen.getByRole('button', { name: '验证并进入' }));

    await screen.findByText('验证码不对，请重新输入');
    expect(onVerify).toHaveBeenCalledWith('000000');

    await user.clear(input);
    await user.type(input, '111111');
    await user.click(screen.getByRole('button', { name: '验证并进入' }));

    await screen.findByText('这个验证码已经用过了，等验证器换下一个');
  });

  it('offers the sign-out escape without asking for a code again', async () => {
    const onSignOut = vi.fn();
    render(<VerifyMfaCard busy={false} onVerify={vi.fn()} onSignOut={onSignOut} />);

    await userEvent.setup().click(screen.getByRole('button', { name: /退\s*出/ }));

    await waitFor(() => expect(onSignOut).toHaveBeenCalledTimes(1));
  });
});
