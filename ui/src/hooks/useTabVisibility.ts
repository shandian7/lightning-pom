import { useCallback } from 'react';
import type { PermissionState } from '../permissions/PermissionProvider';
import { TAB_MENUS, type Tab } from '../tabs';

/**
 * The one visibility rule for a console tab, shared by the shell that draws the menu, the outlet that guards
 * the screen and the header that offers the upgrade entry (F1). Keeping it in one place is the point: the rule
 * is a mix of platform, action and menu checks that used to be copied three times, and one copy had already
 * lost the upgrades branch. The screen's own halves still gate again on load - this only decides what is
 * reachable, never what is authorized on the server.
 */
export function canOpenTab(permissions: PermissionState, tab: Tab): boolean {
  if (tab === 'system') {
    return permissions.permissions?.platformAdmin === true;
  }
  if (tab === 'pipelines') {
    return permissions.permissions?.platformAdmin === true || permissions.canMenu(TAB_MENUS[tab]);
  }
  // Upgrades is a mix: its platform half is a platform administrator's, its agent half belongs to whoever may
  // revoke a machine. It is deliberately absent from the menu catalog, whose pages are granted to every role,
  // so the rule lives here rather than in a seed.
  if (tab === 'upgrades') {
    return (
      permissions.permissions?.platformAdmin === true || permissions.canButton('agents.revoke')
    );
  }
  // The registry routes answer OWNER only, so the page is visible by its action rather than by the page menu
  // every role is granted.
  if (tab === 'registries') {
    return permissions.can('MANAGE_DOCKER_REGISTRY');
  }
  return permissions.canMenu(TAB_MENUS[tab]);
}

/** A memoized visibility predicate for consumers that use it in an effect dependency list. */
export function useTabVisibility(permissions: PermissionState): (tab: Tab) => boolean {
  return useCallback((tab: Tab) => canOpenTab(permissions, tab), [permissions]);
}
