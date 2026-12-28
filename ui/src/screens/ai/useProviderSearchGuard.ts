// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useLayoutEffect, useRef, useState } from 'react';
import type { InputRef } from 'antd/es/input';

/**
 * Guards the provider search field against Chrome re-injecting a learned value (the signed-in account)
 * after mount: the field starts read-only, since no autofill manager writes into a read-only field, and
 * one forced clear after mount removes anything already written. The value unlocks on first focus.
 */
export function useProviderSearchGuard() {
  const providerSearchRef = useRef<InputRef>(null);
  const [searchEditable, setSearchEditable] = useState(false);
  useLayoutEffect(() => {
    const input = providerSearchRef.current?.input as HTMLInputElement | undefined;
    if (input !== undefined && input.value !== '') {
      input.value = '';
    }
  }, []);
  return { providerSearchRef, searchEditable, setSearchEditable };
}
