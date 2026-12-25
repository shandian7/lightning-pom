// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it } from 'vitest';
import { readLineStream, streamFailure } from './stream';

function bodyOf(...chunks: string[]): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder();
  return new ReadableStream<Uint8Array>({
    start(controller) {
      for (const chunk of chunks) {
        controller.enqueue(encoder.encode(chunk));
      }
      controller.close();
    },
  });
}

describe('readLineStream', () => {
  it('joins lines split across chunks and flushes a trailing line without a newline', async () => {
    const lines: string[] = [];
    const failure = await readLineStream(
      bodyOf('{"text":"he', 'llo"}\n  {"text":"world"}\n', '{"kind":"done"}'),
      new AbortController().signal,
      (line) => lines.push(line),
    );

    expect(failure).toBeNull();
    expect(lines).toEqual(['{"text":"hello"}', '{"text":"world"}', '{"kind":"done"}']);
  });

  it('treats an abort as a normal end rather than a failure', async () => {
    const controller = new AbortController();
    const stream = new ReadableStream<Uint8Array>({
      pull() {
        controller.abort();
        return Promise.reject(new DOMException('The stream was aborted.', 'AbortError'));
      },
    });
    const lines: string[] = [];
    const failure = await readLineStream(stream, controller.signal, (line) => lines.push(line));

    expect(failure).toBeNull();
    expect(lines).toEqual([]);
  });

  it('reports a dropped connection as an unreachable Failure', async () => {
    const stream = new ReadableStream<Uint8Array>({
      pull() {
        return Promise.reject(new Error('socket closed'));
      },
    });
    const failure = await readLineStream(stream, new AbortController().signal, () => {});

    expect(failure).toMatchObject({
      kind: 'unreachable',
      code: null,
      message: { text: 'socket closed' },
      detail: { key: 'failure.unreachable' },
    });
  });
});

describe('streamFailure', () => {
  const base = {
    aborted: false,
    timedOut: false,
    timeoutMillis: 1000,
    detailKey: 'failure.unreachable' as const,
    messageFallback: 'stream failed',
  };

  it('returns null when the caller aborted', () => {
    expect(streamFailure(new Error('aborted'), { ...base, aborted: true })).toBeNull();
  });

  it('reports the deadline with the timeout detail', () => {
    expect(streamFailure(new Error('late'), { ...base, timedOut: true })).toEqual({
      kind: 'unreachable',
      code: null,
      message: { key: 'failure.unreachable' },
      detail: { key: 'failure.timeoutDetail', params: { timeout: '1000' } },
    });
  });

  it('keeps the transport reason and falls back when there is none', () => {
    expect(streamFailure(new Error('reset'), base)?.message).toEqual({ text: 'reset' });
    expect(streamFailure('opaque', base)?.message).toEqual({ text: 'stream failed' });
  });
});
