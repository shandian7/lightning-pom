// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useRef, useState } from 'react';
import type { Failure } from '../api/api';
import { shouldEscalate } from './failurePolicy';
import { FailureAlert, type Reporter } from './FailureAlert';

/**
 * A write that failed while its Drawer or Modal is open belongs to that task, not to the shell's global
 * alert region - the operator may have scrolled away from the region or the portal may cover it. This
 * hook keeps one local slot per editor and leaves session-level failures (sign-in, reconnect, password
 * rotation) with the shell, which owns the next step.
 */
export function useLocalWriteFailure(report: Reporter, owner: string) {
  const [failure, setFailure] = useState<Failure | null>(null);
  const reportRef = useRef(report);
  reportRef.current = report;

  const note = useCallback(
    (answer: Failure | null) => {
      const write = reportRef.current(owner);
      if (answer !== null && shouldEscalate(answer)) {
        setFailure(null);
        write(answer);
        return;
      }
      write(null);
      setFailure(answer);
    },
    [owner],
  );

  const clear = useCallback(() => {
    reportRef.current(owner)(null);
    setFailure(null);
  }, [owner]);

  return { failure, note, clear };
}

/** The visible local slot, rendered directly above the form the failed write belongs to. */
export function LocalWriteFailure(props: { failure: Failure | null; onClose: () => void }) {
  if (props.failure === null) {
    return null;
  }
  return (
    <FailureAlert
      failure={props.failure}
      onClose={props.onClose}
      closable={false}
      marginBottom={12}
      focusOnFailure
    />
  );
}
