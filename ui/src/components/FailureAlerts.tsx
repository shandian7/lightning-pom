// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useState } from 'react';
import type { Failure } from '../api/api';
import { FailureAlert } from './FailureAlert';
import { useReporter } from './FailureReporter';
import { ReconnectBanner } from './ReconnectBanner';

/** The one sentence a slot carries, independent of which read happened to report it. */
function failureKey(answer: Failure): string {
  return `${answer.kind}|${answer.code ?? ''}|${'text' in answer.message ? answer.message.text : answer.message.key}`;
}

/**
 * The console's alert region: one named slot per read, rendered above whichever surface the session is on.
 * Keeping the map rendering here means the gate and the work console show the same failures the same way, and
 * closing one is a write into the slot that owns it rather than a blanket clear.
 *
 * <p>While the console is waiting out an unreachable platform, the unreachable slots are folded into the one
 * reconnect banner instead of being drawn one per read. Two reasons, and the second is the real one: a
 * restarting platform fails several reads at once, so the region would otherwise fill with the same sentence
 * repeated under different names; and the sentence itself would be wrong, because "check that it is running"
 * is a diagnosis of a fault, not a description of a restart.
 */
export function FailureAlerts(props: {
  failures: Record<string, Failure>;
  /** The console is waiting for the platform to answer; defaults to not waiting, which draws every slot. */
  reconnecting?: boolean;
}) {
  const report = useReporter();
  const reconnecting = props.reconnecting ?? false;
  // Closing dismisses the *sentence*, not one owner: several reads can carry the same failure, and clearing
  // only the first owner used to let the next copy resurface one render later. The dismissed keys live for
  // the life of the region, so a dismissal survives a re-render but a genuinely new failure (new key) shows.
  const [dismissed, setDismissed] = useState<ReadonlySet<string>>(() => new Set());
  const shown = Object.entries(props.failures)
    .filter(([, answer]) => !(reconnecting && answer.kind === 'unreachable'))
    .filter(([, answer]) => !dismissed.has(failureKey(answer)));
  return (
    <>
      <ReconnectBanner reconnecting={reconnecting} />
      {shown.map(([owner, answer]) => (
        <FailureAlert
          key={owner}
          failure={answer}
          onClose={() => {
            setDismissed((previous) => new Set(previous).add(failureKey(answer)));
            report(owner)(null);
          }}
        />
      ))}
    </>
  );
}
