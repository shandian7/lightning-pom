// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { routeFromHash } from '../tabs';
import { useHashRoute } from './useHashRoute';

afterEach(() => {
  cleanup();
  window.history.replaceState(null, '', '/');
});

describe('a screen-owned hash route', () => {
  it('splits the fragment into segments and keeps the screen first', () => {
    expect(routeFromHash('#/agents/ag-1/docker')).toEqual(['agents', 'ag-1', 'docker']);
    expect(routeFromHash('#/org/settings')).toEqual(['org', 'settings']);
    expect(routeFromHash('#/org')).toEqual(['org']);
    expect(routeFromHash('')).toEqual([]);
  });

  it('writes a section without adding a history step', () => {
    window.history.replaceState(null, '', '/#/org');
    const { result } = renderHook(() => useHashRoute('org'));

    act(() => result.current.navigate('members', true));
    expect(window.location.hash).toBe('#/org/members');
    expect(result.current.segments).toEqual(['org', 'members']);
  });

  it('pushes a detail so the browser Back button can leave it', async () => {
    window.history.replaceState(null, '', '/#/agents');
    const { result } = renderHook(() => useHashRoute('agents'));

    act(() => result.current.navigate('ag-1/overview'));
    await waitFor(() => expect(window.location.hash).toBe('#/agents/ag-1/overview'));
    expect(result.current.segments).toEqual(['agents', 'ag-1', 'overview']);

    act(() => result.current.navigate(''));
    await waitFor(() => expect(window.location.hash).toBe('#/agents'));
    expect(result.current.segments).toEqual(['agents']);
  });
});
