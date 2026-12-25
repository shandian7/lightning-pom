// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect, useState } from 'react';
import { isFailure, listOwnTenants, type TenantOption } from '../api/api';

/**
 * Typing in the picker searches the server rather than this page: a person holding roles in more tenants
 * than one page cannot switch to the hundred-and-first by scrolling. The list is short-circuited while
 * typing, then the search runs once per pause.
 */
export function useTenantSearch() {
  const [search, setSearch] = useState('');
  const [hits, setHits] = useState<TenantOption[] | null>(null);
  useEffect(() => {
    const term = search.trim();
    if (!term) {
      setHits(null);
      return;
    }
    const timer = setTimeout(() => {
      void listOwnTenants(1, 50, term).then((page) => {
        if (!isFailure(page)) {
          setHits(page.records);
        }
      });
    }, 280);
    return () => clearTimeout(timer);
  }, [search]);
  return { search, setSearch, hits };
}
