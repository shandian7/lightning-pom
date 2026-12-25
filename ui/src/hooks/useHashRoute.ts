// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useState } from 'react';
import { routeFromHash, type Tab } from '../tabs';

/**
 * A screen's own slice of the fragment. The first segment is the sidebar tab and is owned by `App`; the
 * remaining segments belong to the mounted screen, so an organisation section or one machine's tab can be
 * linked and survives a reload without teaching the shell about either screen's vocabulary.
 *
 * <p>`navigate('members')` writes `#/org/members`; `navigate('')` returns to the tab itself. Section changes
 * replace the history entry (a tab is not a navigation step), while the machine list's push into a detail
 * uses the default push so the browser Back button leaves the detail.
 */
export function useHashRoute(tab: Tab) {
  const [segments, setSegments] = useState(() => routeFromHash(window.location.hash));

  useEffect(() => {
    const sync = () => setSegments(routeFromHash(window.location.hash));
    window.addEventListener('hashchange', sync);
    return () => window.removeEventListener('hashchange', sync);
  }, []);

  const navigate = useCallback(
    (path: string, replace = false) => {
      const clean = path.replace(/^\/+|\/+$/g, '');
      const hash = clean.length > 0 ? `#/${tab}/${clean}` : `#/${tab}`;
      if (replace) {
        window.history.replaceState(null, '', hash);
        setSegments(routeFromHash(hash));
        return;
      }
      if (window.location.hash === hash) {
        setSegments(routeFromHash(hash));
        return;
      }
      window.location.hash = hash;
    },
    [tab],
  );

  return { segments, navigate };
}
