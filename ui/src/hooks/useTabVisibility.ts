// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback } from 'react';
import type { PermissionState } from '../permissions/PermissionProvider';
import { TAB_MENUS, type Tab } from '../tabs';

type VisibilitySnapshot = {
  actions: readonly string[] | undefined;
  menus: readonly string[] | undefined;
  buttons: readonly string[] | undefined;
  platformAdmin: boolean;
};

function snapshotOf(permissions: PermissionState): VisibilitySnapshot {
  return {
    actions: permissions.permissions?.actions,
    menus: permissions.permissions?.menus,
    buttons: permissions.permissions?.buttons,
    platformAdmin: permissions.permissions?.platformAdmin === true,
  };
}

/**
 * The one visibility rule for a console tab, shared by the shell that draws the menu, the outlet that guards
 * the screen and the header that offers the upgrade entry (F1). Keeping it in one place is the point: the rule
 * is a mix of platform, action and menu checks that used to be copied three times, and one copy had already
 * lost the upgrades branch. The screen's own halves still gate again on load - this only decides what is
 * reachable, never what is authorized on the server.
 */
function canOpenSnapshot(snapshot: VisibilitySnapshot, tab: Tab): boolean {
  if (tab === 'system') {
    return snapshot.platformAdmin;
  }
  if (tab === 'kb') {
    return (
      snapshot.platformAdmin ||
      snapshot.actions?.includes('USE_KB_SEARCH') === true ||
      snapshot.actions?.includes('MANAGE_KB') === true
    );
  }
  if (tab === 'mcp') {
    return (
      snapshot.platformAdmin ||
      snapshot.actions?.includes('MANAGE_MCP_SERVERS') === true ||
      snapshot.actions?.includes('MANAGE_MCP_CLIENTS') === true
    );
  }
  if (tab === 'ai') {
    return snapshot.platformAdmin || snapshot.menus?.includes(TAB_MENUS[tab]) === true;
  }
  if (tab === 'pipelines') {
    return snapshot.platformAdmin || snapshot.menus?.includes(TAB_MENUS[tab]) === true;
  }
  // Upgrades is a mix: its platform half is a platform administrator's, its agent half belongs to whoever may
  // revoke a machine. It is deliberately absent from the menu catalog, whose pages are granted to every role,
  // so the rule lives here rather than in a seed.
  if (tab === 'upgrades') {
    return snapshot.platformAdmin || snapshot.buttons?.includes('agents.revoke') === true;
  }
  // The registry routes answer OWNER only, so the page is visible by its action rather than by the page menu
  // every role is granted.
  if (tab === 'registries') {
    return snapshot.actions?.includes('MANAGE_DOCKER_REGISTRY') === true;
  }
  return snapshot.menus?.includes(TAB_MENUS[tab]) === true;
}

export function canOpenTab(permissions: PermissionState, tab: Tab): boolean {
  return canOpenSnapshot(snapshotOf(permissions), tab);
}

/** A visibility predicate that changes only when the permission lists it reads change. */
export function useTabVisibility(permissions: PermissionState): (tab: Tab) => boolean {
  const actions = permissions.permissions?.actions;
  const menus = permissions.permissions?.menus;
  const buttons = permissions.permissions?.buttons;
  const platformAdmin = permissions.permissions?.platformAdmin === true;
  return useCallback(
    (tab: Tab) => canOpenSnapshot({ actions, menus, buttons, platformAdmin }, tab),
    [actions, menus, buttons, platformAdmin],
  );
}
