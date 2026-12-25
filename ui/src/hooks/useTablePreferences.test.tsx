// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { PreferenceScopeProvider } from '../preferences/PreferenceScope';
import {
  DEFAULT_TABLE_PREFERENCES,
  readTablePreferences,
  resetTablePreferencesCache,
  useTablePreferences,
} from './useTablePreferences';

/**
 * Table preferences are per user and per tenant (F13): one operator's density or hidden columns must never
 * follow another, and a tenant switch must not inherit the previous tenant's layout.
 */
let testScope = { userId: 'u-1', tenant: 't-1' };

function TestWrapper({ children }: { children: React.ReactNode }) {
  return <PreferenceScopeProvider value={testScope}>{children}</PreferenceScopeProvider>;
}

function setScope(userId: string, tenant: string) {
  testScope = { userId, tenant };
}

const keyFor = (userId: string, tenant: string) =>
  `lightningpom.table.prefs.${tenant}.${userId}.agents`;

describe('useTablePreferences', () => {
  beforeEach(() => {
    setScope('u-1', 't-1');
    localStorage.clear();
    resetTablePreferencesCache();
  });
  afterEach(() => {
    localStorage.clear();
    resetTablePreferencesCache();
  });

  it('starts from the defaults that reproduce the old table', () => {
    const { result } = renderHook(() => useTablePreferences('agents'), {
      wrapper: TestWrapper,
    });
    expect(result.current.prefs).toEqual(DEFAULT_TABLE_PREFERENCES);
  });

  it('persists an update under the tenant and user key', () => {
    const { result } = renderHook(() => useTablePreferences('agents'), {
      wrapper: TestWrapper,
    });
    act(() => result.current.update({ density: 'large', hidden: ['version'] }));
    expect(readTablePreferences(keyFor('u-1', 't-1'))).toMatchObject({
      density: 'large',
      hidden: ['version'],
    });
  });

  it('keeps another user and another tenant independent', () => {
    const first = renderHook(() => useTablePreferences('agents'), {
      wrapper: TestWrapper,
    });
    act(() => first.result.current.update({ density: 'large' }));
    setScope('u-2', 't-1');
    const second = renderHook(() => useTablePreferences('agents'), { wrapper: TestWrapper });
    expect(second.result.current.prefs.density).toBe('small');
    setScope('u-1', 't-2');
    const third = renderHook(() => useTablePreferences('agents'), { wrapper: TestWrapper });
    expect(third.result.current.prefs.density).toBe('small');
  });

  it('resets back to the defaults', () => {
    const { result } = renderHook(() => useTablePreferences('agents'), {
      wrapper: TestWrapper,
    });
    act(() => result.current.update({ view: 'cards' }));
    act(() => result.current.reset());
    expect(result.current.prefs).toEqual(DEFAULT_TABLE_PREFERENCES);
  });
});
