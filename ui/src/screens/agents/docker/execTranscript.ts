// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { ExecChunk } from '../../../api/api';

/** The transcript stops growing long before the DOM complains, for the same reason the log pane caps itself. */
const DISPLAY_LIMIT = 512 * 1024;

/**
 * Appends polled chunks and trims the oldest rows past the display limit. The running `transcriptBytes`
 * counter avoids re-totalling the transcript on every dropped chunk.
 */
export function appendChunks(
  current: ExecChunk[],
  incoming: ExecChunk[],
  transcriptBytes: { current: number },
): ExecChunk[] {
  let next = [...current, ...incoming];
  for (const chunk of incoming) {
    transcriptBytes.current += chunk.text.length;
  }
  while (transcriptBytes.current > DISPLAY_LIMIT && next.length > 1) {
    const first = next[0];
    if (first === undefined) {
      break;
    }
    transcriptBytes.current -= first.text.length;
    next = next.slice(1);
  }
  return next;
}
