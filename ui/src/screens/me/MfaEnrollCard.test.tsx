import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Reporter } from '../../components/FailureAlert';
import { MfaEnrollCard } from './MfaEnrollCard';

vi.mock('./MfaEnrollmentPanel', () => ({
  MfaEnrollmentPanel: () => <div data-testid="mfa-enroll-panel" />,
}));

function reporter(): Reporter {
  return () => vi.fn();
}

afterEach(() => {
  cleanup();
});

describe('the forced enrollment card', () => {
  it('explains the lock and mounts the shared enrollment panel', async () => {
    const onEnrolled = vi.fn(async () => undefined);
    render(<MfaEnrollCard report={reporter()} onEnrolled={onEnrolled} />);

    expect(screen.getByTestId('mfa-enroll-panel')).toBeTruthy();
    expect(screen.getAllByText(/二次验证/).length).toBeGreaterThan(0);
  });
});
