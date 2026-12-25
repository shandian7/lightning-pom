// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { createContext, useContext, type ReactNode } from 'react';

/**
 * The identity a stored preference belongs to (F7/F13). Table preferences used to be thinkable as one global
 * localStorage key, which would leak one account's column choices into another's - or one tenant's into the
 * next after a switch. The shell injects the signed-in identity once; the table components read it without
 * every one of the 26 screens having to thread `who` through their props.
 *
 * The default is an empty scope: a table rendered on its own (in a test, or in a dialog outside the console)
 * still works, it simply stores under a neutral key rather than crashing for lack of a provider.
 */
export type PreferenceScopeValue = { userId: string; tenant: string };

const EMPTY: PreferenceScopeValue = { userId: 'anon', tenant: 'anon' };

const PreferenceScope = createContext<PreferenceScopeValue>(EMPTY);

export function PreferenceScopeProvider(props: {
  value: PreferenceScopeValue;
  children: ReactNode;
}) {
  return <PreferenceScope.Provider value={props.value}>{props.children}</PreferenceScope.Provider>;
}

export function usePreferenceScope(): PreferenceScopeValue {
  return useContext(PreferenceScope);
}
