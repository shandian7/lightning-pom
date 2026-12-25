// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { Failure } from '../../api/api';
import type { MessageKey } from '../../i18n/i18n';

export interface TerminalFrame {
  type?: string;
  data?: string;
  code?: string | number;
  error?: string;
  reason?: string;
}

const FRAME_MESSAGES: Record<string, MessageKey> = {
  ASSET_UNREACHABLE: 'failure.code.assetUnreachable',
  SSH_AUTH_FAILED: 'failure.code.sshAuthFailed',
  HOST_KEY_CHANGED: 'failure.code.hostKeyChanged',
  HOST_KEY_UNPINNED: 'failure.code.hostKeyUnpinned',
  TERMINAL_LIMIT: 'failure.code.terminalLimit',
  TERMINAL_TICKET_EXPIRED: 'failure.code.terminalTicketExpired',
  NOT_FOUND: 'failure.code.notFound',
  INVALID_REQUEST: 'failure.code.invalidRequest',
};

export function frameFailure(code: string | undefined, message: string | undefined): Failure {
  const known = code === undefined ? undefined : FRAME_MESSAGES[code];
  return {
    kind: 'unknown',
    code: code ?? null,
    message:
      message !== undefined && message.length > 0
        ? { text: message }
        : known !== undefined
          ? { key: known }
          : code !== undefined
            ? { text: code }
            : { key: 'failure.terminalFailed' },
    detail:
      known !== undefined && message !== undefined && message.length > 0
        ? { key: known }
        : undefined,
  };
}
