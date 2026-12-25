// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { FiledInstructionState, RunningCommandsPage } from '../../api/api';
import type { MessageKey } from '../../i18n/i18n';

/** The sentence key for a filed instruction's state, shared by the machine panel and its tests. */
export function instructionStateKey(state: FiledInstructionState): MessageKey {
  switch (state) {
    case 'PENDING':
      return 'agents.instruction.pending';
    case 'DELIVERED':
      return 'agents.instruction.delivered';
    case 'EXPIRED':
      return 'agents.instruction.expired';
    case 'ABSENT':
      return 'agents.instruction.absent';
  }
}

/** The empty-running-mirror sentence: "never reported" differs from "reported nothing". */
export function runningEmptyKey(page: RunningCommandsPage | null): MessageKey {
  return page?.runningCommandsAdvertised === false
    ? 'agents.running.neverReported'
    : 'agents.running.empty';
}
