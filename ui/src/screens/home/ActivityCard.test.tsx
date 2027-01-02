// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { AuditEntry } from '../../api/api';
import { resetTablePreferencesCache } from '../../hooks/useTablePreferences';
import { PreferenceScopeProvider } from '../../preferences/PreferenceScope';
import { ActivityCard } from './ActivityCard';

const ENTRY: AuditEntry = {
  seq: 1,
  id: 'audit-1',
  occurredAtEpochMillis: 1_700_000_000_000,
  actor: 'admin',
  action: 'LOGIN',
  target: 'console',
  detail: '',
  hash: 'a'.repeat(64),
  prevHash: 'b'.repeat(64),
  sourceIp: null,
  ipScope: 'NONE',
  ipLocation: null,
};

beforeEach(() => {
  localStorage.clear();
  resetTablePreferencesCache();
});

afterEach(cleanup);

describe('the recent-activity card', () => {
  /**
   * The display door lives in the card header while the toolbar stays out of the body, so it must drive
   * the same preferences the body reads. The card view was offered but ignored once `tableUi={false}`
   * gated the body as well as the toolbar.
   */
  it('honours the card view chosen through its header settings', async () => {
    const user = userEvent.setup();
    render(
      <PreferenceScopeProvider value={{ userId: 'u-1', tenant: 't-1' }}>
        <ActivityCard loading={false} entries={[ENTRY]} />
      </PreferenceScopeProvider>,
    );

    await user.click(screen.getByText('显示设置'));
    await user.click(screen.getByText('卡片'));

    expect(document.querySelector('.lp-table-cards')).not.toBeNull();
    expect(screen.getByText('admin')).toBeTruthy();
  });
});
