// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Shared transport helpers for routes whose answer is a followed stream rather than a buffered JSON body.
 *
 * <p>A dropped connection on a stream is the same fact as any other unanswered read, so it travels as a
 * {@code Failure}; an abort is the caller closing the stream and is not an error. Keeping both rules here
 * stops each stream route from re-deriving them slightly differently.
 */

import type { MessageKey } from '../i18n/i18n';
import { unreachableFailure, type Failure } from './core';

/**
 * Feeds each trimmed newline-delimited line of a text body to `onLine`, carrying incomplete lines across
 * chunk boundaries. Aborting the signal returns normally; any other read failure becomes an unreachable
 * {@link Failure}.
 */
export async function readLineStream(
  body: ReadableStream<Uint8Array>,
  signal: AbortSignal,
  onLine: (line: string) => void,
): Promise<Failure | null> {
  const reader = body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) {
        break;
      }
      buffer += decoder.decode(value, { stream: true });
      let newline = buffer.indexOf('\n');
      while (newline >= 0) {
        const line = buffer.slice(0, newline).trim();
        buffer = buffer.slice(newline + 1);
        onLine(line);
        newline = buffer.indexOf('\n');
      }
    }
  } catch (error) {
    if (signal.aborted) {
      return null;
    }
    return unreachableFailure(error);
  }
  const rest = (buffer + decoder.decode()).trim();
  if (rest.length > 0) {
    onLine(rest);
  }
  return null;
}

export interface StreamFailureContext {
  /** The caller closed the stream: a local stop, not a failure. */
  aborted: boolean;
  /** The overall deadline fired while the caller was still listening. */
  timedOut: boolean;
  timeoutMillis: number;
  /** Detail key for a transport failure that was not a timeout. */
  detailKey: MessageKey;
  /** Message used when the browser supplied no error text. */
  messageFallback: string;
}

/**
 * Classifies a stream transport error: caller abort is a normal end, a deadline is reported as the
 * unreachable control plane with the timeout detail, and anything else keeps the browser's reason behind
 * the localized detail key.
 */
export function streamFailure(error: unknown, context: StreamFailureContext): Failure | null {
  if (context.aborted) {
    return null;
  }
  if (context.timedOut) {
    return {
      kind: 'unreachable',
      code: null,
      message: { key: 'failure.unreachable' },
      detail: { key: 'failure.timeoutDetail', params: { timeout: String(context.timeoutMillis) } },
    };
  }
  return {
    kind: 'unreachable',
    code: null,
    message: {
      text:
        error instanceof Error && error.message.length > 0
          ? error.message
          : context.messageFallback,
    },
    detail: { key: context.detailKey },
  };
}
