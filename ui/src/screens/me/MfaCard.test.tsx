// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FailureReporterProvider } from '../../components/FailureReporter';
import type { Reporter } from '../../components/FailureAlert';
import { MfaCard } from './MfaCard';

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

type Handler = (url: string, init?: RequestInit) => Promise<Response>;
let handler: Handler;

beforeEach(() => {
  handler = async () => answered(404, {});
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) => handler(url, init)),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function reporter() {
  const slots = new Map<string, (answer: unknown) => void>();
  const report: Reporter = (owner: string) => {
    let write = slots.get(owner);
    if (write === undefined) {
      write = vi.fn();
      slots.set(owner, write);
    }
    return write as (answer: unknown) => void;
  };
  return { report, slots };
}

const NOT_ENROLLED = { enrolled: false, pending: false, required: false };

function renderCard(report: Reporter) {
  return render(
    <FailureReporterProvider report={report}>
      <MfaCard />
    </FailureReporterProvider>,
  );
}

describe('the second-factor card in my account', () => {
  it('does not offer to disable a factor the roles require', async () => {
    handler = async (url) => {
      if (url === '/api/v1/session/mfa') {
        return answered(200, { enrolled: true, pending: false, required: true });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    renderCard(report);

    await screen.findByText('已开启');
    expect(screen.getByText('部署策略要求开启')).toBeTruthy();
    expect(
      screen.getByText('这个账号的角色要求二次验证，不能关闭；只有 OWNER 能重置它。'),
    ).toBeTruthy();
    expect(screen.queryByRole('button', { name: '关闭二次验证' })).toBeNull();
  });

  it('waits for an explicit click, then enrolls and confirms a code', async () => {
    let status = NOT_ENROLLED;
    let activated: unknown = null;
    let enrollCalls = 0;
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/session/mfa' && (init?.method ?? 'GET') === 'GET') {
        return answered(200, status);
      }
      if (url === '/api/v1/session/mfa/enroll') {
        enrollCalls += 1;
        return answered(200, { secret: 'JBSWY3DPEHPK3PXP', otpauthUri: 'otpauth://totp/x' });
      }
      if (url === '/api/v1/session/mfa/activate') {
        activated = JSON.parse(String(init?.body));
        status = { enrolled: true, pending: false, required: false };
        return new Response(null, { status: 204 });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    renderCard(report);

    await screen.findByText('未开启');
    expect(enrollCalls).toBe(0);
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: '开启二次验证' }));
    await screen.findByText('JBSWY3DPEHPK3PXP');
    expect(enrollCalls).toBe(1);
    const code = document.querySelector('#code');
    if (!(code instanceof HTMLInputElement)) {
      expect.fail('the enrollment panel did not render its code input');
    }
    await user.type(code, '123456');
    await user.click(screen.getByRole('button', { name: '确认并启用' }));

    await waitFor(() => expect(activated).toEqual({ code: '123456' }));
    await screen.findByText('已开启');
  });

  it('shows the refusal beside the card instead of pushing it into the shell', async () => {
    handler = async (url) => {
      if (url === '/api/v1/session/mfa') {
        return answered(403, { error: 'principal may not', code: 'FORBIDDEN' });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();

    renderCard(report);

    await screen.findByText('没读到二次验证状态');
    // A refusal this card can show itself stays here; only session-level refusals reach the shell.
    expect(screen.getByText('FORBIDDEN')).toBeTruthy();
    expect(slots.get('mfa-status')).toHaveBeenLastCalledWith(null);
  });

  it('reads the state again when the inline retry is pressed', async () => {
    let reads = 0;
    handler = async (url) => {
      if (url === '/api/v1/session/mfa') {
        reads += 1;
        return reads === 1
          ? answered(403, { error: 'principal may not', code: 'FORBIDDEN' })
          : answered(200, NOT_ENROLLED);
      }
      return answered(404, {});
    };
    const { report } = reporter();
    const user = userEvent.setup();

    renderCard(report);

    await screen.findByText('FORBIDDEN');
    await user.click(screen.getByRole('button', { name: /重\s*试/ }));

    await screen.findByText('未开启');
    expect(reads).toBe(2);
    expect(screen.queryByText('FORBIDDEN')).toBeNull();
  });
});
