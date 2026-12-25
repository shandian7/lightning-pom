// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { UsageCard } from './UsageCard';

const readUsage = vi.fn(async (days: number) => ({
  current: { agents: 2, scripts: 3, builds: 4, transfers: 5, alerts: 6 },
  timeline: [{ day: '2026-11-25', builds: days, transfers: 2, alerts: 3 }],
}));

vi.mock('../../api/api', async (importOriginal) => {
  const original = await importOriginal<typeof import('../../api/api')>();
  return { ...original, readUsage: (days: number) => readUsage(days) };
});

function reporter(): Reporter {
  return () => vi.fn();
}

afterEach(() => {
  cleanup();
  readUsage.mockClear();
});

describe('the usage card', () => {
  it('reads 30 days first and re-reads 7 days when the window changes', async () => {
    render(
      <FailureReporterProvider report={reporter()}>
        <UsageCard />
      </FailureReporterProvider>,
    );

    await waitFor(() => expect(readUsage).toHaveBeenCalledWith(30));
    const user = userEvent.setup();
    await user.click(screen.getByText('7d'));
    await waitFor(() => expect(readUsage).toHaveBeenCalledWith(7));
    expect(screen.getAllByText('2026-11-25').length).toBeGreaterThan(0);
  });
});
