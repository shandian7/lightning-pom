import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it } from 'vitest';
import type { Failure } from '../api/api';
import { FailureAlert } from './FailureAlert';
import { useUiLocale } from '../i18n/i18n';

afterEach(cleanup);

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
});
