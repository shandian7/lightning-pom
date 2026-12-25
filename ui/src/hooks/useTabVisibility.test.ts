// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it } from 'vitest';
import type { PermissionView } from '../api/api';
import type { PermissionState } from '../permissions/PermissionProvider';
import { canOpenTab } from './useTabVisibility';

/**
 * The one visibility rule behind the menu, the outlet and the header (F1). These cases are the reason the
 * rule lives in one function: the three copies used to drift, and this locks every branch in one place.
 */
function state(view: Partial<PermissionView>): PermissionState {
  const snapshot = {
    userId: 'u-1',
    tenantId: 't-1',
    platformAdmin: false,
    roles: [],
    actions: [] as string[],
    menus: [] as string[],
    buttons: [] as string[],
    scopes: {},
    ...view,
  } as PermissionView;
  return {
    permissions: snapshot,
    loaded: true,
    failed: false,
    failure: null,
    can: (action) => snapshot.actions.includes(action),
    canMenu: (code) => snapshot.menus.includes(code),
    canButton: (code) => snapshot.buttons.includes(code),
    reload: async () => {},
  };
}

describe('canOpenTab', () => {
  it('gives system to the platform administrator only', () => {
    expect(canOpenTab(state({ platformAdmin: true, menus: ['system'] }), 'system')).toBe(true);
    expect(canOpenTab(state({ menus: ['system'] }), 'system')).toBe(false);
  });

  it('gives AI to a platform administrator even without the menu grant, otherwise by ai menu', () => {
    expect(canOpenTab(state({ platformAdmin: true }), 'ai')).toBe(true);
    expect(canOpenTab(state({ menus: ['ai'] }), 'ai')).toBe(true);
    expect(canOpenTab(state({}), 'ai')).toBe(false);
  });

  it('gives pipelines to a platform administrator for global admission management', () => {
    expect(canOpenTab(state({ platformAdmin: true }), 'pipelines')).toBe(true);
    expect(canOpenTab(state({ menus: ['pipelines'] }), 'pipelines')).toBe(true);
    expect(canOpenTab(state({}), 'pipelines')).toBe(false);
  });

  it('gives upgrades to a platform administrator or whoever may revoke a machine', () => {
    expect(canOpenTab(state({ platformAdmin: true }), 'upgrades')).toBe(true);
    expect(canOpenTab(state({ buttons: ['agents.revoke'] }), 'upgrades')).toBe(true);
    expect(canOpenTab(state({ menus: ['upgrades'] }), 'upgrades')).toBe(false);
  });

  it('gives MCP to a platform administrator or either management action', () => {
    expect(canOpenTab(state({ platformAdmin: true }), 'mcp')).toBe(true);
    expect(canOpenTab(state({ actions: ['MANAGE_MCP_SERVERS'] }), 'mcp')).toBe(true);
    expect(canOpenTab(state({ actions: ['MANAGE_MCP_CLIENTS'] }), 'mcp')).toBe(true);
    expect(canOpenTab(state({ menus: ['mcp'] }), 'mcp')).toBe(false);
    expect(canOpenTab(state({}), 'mcp')).toBe(false);
  });

  it('gives registries by action, not by the page menu', () => {
    expect(canOpenTab(state({ actions: ['MANAGE_DOCKER_REGISTRY'] }), 'registries')).toBe(true);
    expect(canOpenTab(state({ menus: ['registries'] }), 'registries')).toBe(false);
  });

  it('gives the knowledge base to a platform administrator, a searcher or a manager', () => {
    expect(canOpenTab(state({ platformAdmin: true }), 'kb')).toBe(true);
    expect(canOpenTab(state({ actions: ['USE_KB_SEARCH'] }), 'kb')).toBe(true);
    expect(canOpenTab(state({ actions: ['MANAGE_KB'] }), 'kb')).toBe(true);
    expect(canOpenTab(state({}), 'kb')).toBe(false);
  });

  it('does not give the knowledge base through the page menu', () => {
    expect(canOpenTab(state({ menus: ['kb'] }), 'kb')).toBe(false);
  });

  it('gives every other tab by its page menu', () => {
    expect(canOpenTab(state({ menus: ['agents'] }), 'agents')).toBe(true);
    expect(canOpenTab(state({ menus: ['agents'] }), 'scripts')).toBe(false);
  });
});
