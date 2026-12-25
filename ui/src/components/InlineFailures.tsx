// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { Failure } from '../api/api';
import { FailureAlert } from './FailureAlert';
import { shouldEscalate } from './failurePolicy';

function failureKey(failure: Failure): string {
  const sentence = 'text' in failure.message ? failure.message.text : failure.message.key;
  return `${failure.kind}|${failure.code ?? ''}|${sentence}`;
}

/**
 * A page or card keeps its reads' failures next to the data they belong to, instead of pushing every one of
 * them into the shell's alert region. Identical answers are folded together because a tenant-wide outage
 * otherwise produces one copy of the same sentence per read. Session-level refusals (401, unreachable,
 * password-change required) are deliberately left to the shell, which owns sign-out, reconnect and rotate.
 * The caller owns the retry: it is the same refresh that produced these answers, not a second request path
 * that can drift.
 */
export function InlineFailures(props: {
  failures: ReadonlyArray<Failure | null | undefined>;
  onRetry: () => void;
}) {
  const unique = new Map<string, Failure>();
  for (const failure of props.failures) {
    if (failure !== null && failure !== undefined && !shouldEscalate(failure)) {
      const key = failureKey(failure);
      if (!unique.has(key)) {
        unique.set(key, failure);
      }
    }
  }
  if (unique.size === 0) {
    return null;
  }
  return (
    <div className="lp-inline-failures">
      {[...unique.entries()].map(([key, failure]) => (
        <FailureAlert
          key={key}
          failure={failure}
          onClose={() => {}}
          onRetry={props.onRetry}
          closable={false}
          marginBottom={0}
        />
      ))}
    </div>
  );
}
