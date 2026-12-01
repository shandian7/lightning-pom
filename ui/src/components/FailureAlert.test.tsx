import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Failure } from '../api/api';
import { FailureAlert } from './FailureAlert';
import { setLocale, useUiLocale } from '../i18n/i18n';

afterEach(() => {
  cleanup();
  // The language-switch test leaves the module-level locale in English; later cases assert Chinese copy.
  setLocale('zh');
});

/**
 * The harness subscribes to the locale the way the real screens do: a language switch re-renders the
 * tree, and an alert that is already on screen must follow. That behavior was a measured defect once
 * (README §证据), because a failure that froze its own language told the operator two different
 * stories depending on when the request failed.
 */
function Harness(props: { failure: Failure }) {
  const { locale, setLocale } = useUiLocale();
  return (
    <div>
      <button type="button" onClick={() => setLocale(locale === 'zh' ? 'en' : 'zh')}>
        switch
      </button>
      <FailureAlert failure={props.failure} onClose={() => {}} />
    </div>
  );
}

const UNREACHABLE: Failure = {
  kind: 'unreachable',
  code: null,
  message: { key: 'failure.unreachable' },
  detail: { text: 'connection refused' },
};

const CERTIFICATE_DOWN: Failure = {
  kind: 'unknown',
  code: 'SYSTEM_CERTIFICATE_UNAVAILABLE',
  message: { text: 'lightningpom.system.certificate-key is not configured' },
  detail: { key: 'failure.code.systemCertificateUnavailable' },
};

describe('a failure on screen', () => {
  it('shows the machine code as itself, the one line that is the same in every language', () => {
    render(<Harness failure={{ ...UNREACHABLE, code: 'AGENT_UNREACHABLE' }} />);
    expect(screen.getByText('AGENT_UNREACHABLE')).toBeTruthy();
  });

  it('follows a language switch after it is already rendered', async () => {
    const user = userEvent.setup();
    render(<Harness failure={UNREACHABLE} />);

    expect(screen.getByText('控制面没有应答，请确认它在运行')).toBeTruthy();
    await user.click(screen.getByText('switch'));
    expect(
      screen.getByText('The control plane did not answer; check that it is running'),
    ).toBeTruthy();
    expect(screen.getByText('connection refused')).toBeTruthy();
  });

  it('leads with our sentence and folds the contract text into technical details', () => {
    render(<FailureAlert failure={CERTIFICATE_DOWN} onClose={() => {}} />);

    expect(screen.getByText('证书存储不可用')).toBeTruthy();
    expect(screen.getByText('配置问题')).toBeTruthy();
    expect(screen.getByText(/系统未配置证书加密密钥/)).toBeTruthy();
    expect(screen.getByText(/影响范围：证书页/)).toBeTruthy();
    expect(screen.getByText('技术详情')).toBeTruthy();
    expect(screen.getByText('lightningpom.system.certificate-key is not configured')).toBeTruthy();
  });

  it('offers an inline retry without taking over the close affordance', async () => {
    const user = userEvent.setup();
    const retry = vi.fn();
    render(
      <FailureAlert
        failure={CERTIFICATE_DOWN}
        onClose={() => {}}
        onRetry={retry}
        closable={false}
      />,
    );

    await user.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(retry).toHaveBeenCalledTimes(1);
    expect(document.querySelector('button.ant-alert-close-icon')).toBeNull();
  });
});
