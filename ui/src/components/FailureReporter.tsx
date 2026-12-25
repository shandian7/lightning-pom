// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { createContext, useContext, useMemo, type ReactNode } from 'react';
import type { Failure } from '../api/api';
import type { Reporter } from './FailureAlert';

const FailureReporterContext = createContext<Reporter | null>(null);

/**
 * Puts the console's one Reporter within reach of every screen, so split components stop receiving it
 * through props. Legacy screens can keep taking `report` until they migrate; new components read it here.
 */
export function FailureReporterProvider(props: { report: Reporter; children: ReactNode }) {
  return <FailureReporterContext value={props.report}>{props.children}</FailureReporterContext>;
}

/**
 * The console's one reporter, for components that own several slots or forward an arbitrary owner. Components
 * with a fixed slot should prefer `useReport` so the slot name reads beside its use.
 */
export function useReporter(): Reporter {
  const reporter = useContext(FailureReporterContext);
  if (reporter === null) {
    throw new Error('useReporter() must be used inside FailureReporterProvider');
  }
  return reporter;
}

/**
 * The callback that owns one named alert slot. The reporter already returns the same callback for the same
 * owner on every render, and memoising on top of it keeps that stable identity obvious at the call site.
 */
export function useReport(scope: string): (answer: Failure | null) => void {
  const reporter = useReporter();
  return useMemo(() => reporter(scope), [reporter, scope]);
}
