// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { parseSseBuffer, streamAiChat } from './ai';
import { isFailure } from './core';

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

beforeEach(() => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 'csrf-1', headerName: 'X-CSRF' });
      }
      return new Response('event: done\ndata: OK\n\n', { status: 200 });
    }),
  );
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('SSE parsing', () => {
  it('keeps an incomplete event for the next chunk and joins multi-line data', () => {
    const first = parseSseBuffer('event: delta\ndata: 你\n\nevent: delta\ndata: hel');
    expect(first.events).toEqual([{ event: 'delta', data: '你' }]);
    expect(first.remainder).toBe('event: delta\ndata: hel');

    const second = parseSseBuffer(`${first.remainder}lo\ndata: 世界\n\n`);
    expect(second.events).toEqual([{ event: 'delta', data: 'hello\n世界' }]);
    expect(second.remainder).toBe('');
  });

  it('accepts CRLF event boundaries and treats delta data as raw text', () => {
    const parsed = parseSseBuffer('event: delta\r\ndata: {"answer":\r\n\r\n');
    expect(parsed.events).toEqual([{ event: 'delta', data: '{"answer":' }]);
  });
});

describe('streamAiChat', () => {
  it('takes CSRF, sends the full messages and stops reading after done', async () => {
    const onDelta = vi.fn();
    const onDone = vi.fn();
    const failure = await streamAiChat(
      { messages: [{ role: 'user', content: '你好' }], modelId: 'm-1' },
      { onDelta, onDone },
    );

    expect(failure).toBeNull();
    expect(onDone).toHaveBeenCalledWith('OK');
    const calls = vi.mocked(fetch).mock.calls;
    expect(calls[0]?.[0]).toBe('/api/v1/csrf');
    const [url, init] = calls[1] as [string, RequestInit];
    expect(url).toBe('/api/v1/ai/chat');
    expect(init?.headers).toMatchObject({
      Accept: 'text/event-stream',
      'X-CSRF': 'csrf-1',
    });
    expect(JSON.parse(String(init?.body))).toMatchObject({
      messages: [{ role: 'user', content: '你好' }],
      modelId: 'm-1',
    });
  });

  it('dispatches tool trace events and keeps optional malformed traces non-fatal', async () => {
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 'csrf-1', headerName: 'X-CSRF' });
      }
      const body = [
        'event: run_started\ndata: {"runId":"run-1"}\n\n',
        'event: tool_start\ndata: {"callId":"call-1","serverId":"s","serverName":"Ops","toolName":"list","status":"RUNNING"}\n\n',
        'event: tool_result\ndata: {"callId":"call-1","serverId":"s","serverName":"Ops","toolName":"list","status":"OK","outputExcerptMasked":"ok"}\n\n',
        'event: tool_start\ndata: not-json\n\n',
        'event: done\ndata: OK\n\n',
      ].join('');
      return new Response(body, { status: 200 });
    });
    const onToolEvent = vi.fn();
    const onRunStarted = vi.fn();
    const onDone = vi.fn();

    const failure = await streamAiChat(
      { prompt: 'hello', mcpServerIds: ['server-1'] },
      { onDelta: () => {}, onDone, onToolEvent, onRunStarted },
    );

    expect(failure).toBeNull();
    expect(onRunStarted).toHaveBeenCalledWith('run-1');
    expect(onToolEvent).toHaveBeenCalledTimes(2);
    expect(onToolEvent.mock.calls[1]?.[1]).toMatchObject({ callId: 'call-1', status: 'OK' });
    expect(onDone).toHaveBeenCalledWith('OK');
  });

  it('turns an SSE error event into a Failure with its stable category', async () => {
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 'csrf-1', headerName: 'X-CSRF' });
      }
      return new Response('event: error\ndata: RATE_LIMIT\n\n', { status: 200 });
    });
    const onError = vi.fn();

    const failure = await streamAiChat(
      { prompt: 'hello' },
      { onDelta: () => {}, onDone: () => {}, onError },
    );

    expect(onError).toHaveBeenCalledWith('RATE_LIMIT');
    if (!isFailure(failure)) throw new Error('expected an AI stream failure');
    expect(failure.code).toBe('RATE_LIMIT');
  });

  it('classifies a non-2xx answer through the shared failure vocabulary', async () => {
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 'csrf-1', headerName: 'X-CSRF' });
      }
      return answered(403, { error: 'not allowed', code: 'FORBIDDEN' });
    });

    const failure = await streamAiChat(
      { prompt: 'hello' },
      { onDelta: () => {}, onDone: () => {} },
    );

    if (!isFailure(failure)) throw new Error('expected a forbidden failure');
    expect(failure.code).toBe('FORBIDDEN');
  });

  it('dispatches knowledge-base trace and source events to their callbacks', async () => {
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 'csrf-1', headerName: 'X-CSRF' });
      }
      const sources = [
        {
          documentId: 'd1',
          datasetId: 'ds1',
          documentTitle: 'Runbook',
          heading: 'Rotate',
          score: 0.91,
          ordinal: 2,
        },
      ];
      const body = [
        'event: kb_trace\ndata: {"stage":"RETRIEVE","status":"OK","millis":12,"detail":null}\n\n',
        `event: kb_sources\ndata: ${JSON.stringify(sources)}\n\n`,
        'event: delta\ndata: 答案\n\n',
        'event: done\ndata: OK\n\n',
      ].join('');
      return new Response(body, { status: 200 });
    });
    const onKbTrace = vi.fn();
    const onKbSources = vi.fn();
    const onDelta = vi.fn();
    const onDone = vi.fn();

    const failure = await streamAiChat(
      { prompt: 'hello' },
      { onDelta, onDone, onKbTrace, onKbSources },
    );

    expect(failure).toBeNull();
    expect(onKbTrace).toHaveBeenCalledWith({
      stage: 'RETRIEVE',
      status: 'OK',
      millis: 12,
      detail: null,
    });
    expect(onKbSources).toHaveBeenCalledTimes(1);
    expect(onKbSources.mock.calls[0]?.[0]).toEqual([
      {
        documentId: 'd1',
        datasetId: 'ds1',
        documentTitle: 'Runbook',
        heading: 'Rotate',
        score: 0.91,
        ordinal: 2,
      },
    ]);
    expect(onDelta).toHaveBeenCalledWith('答案');
    expect(onDone).toHaveBeenCalledWith('OK');
  });

  it('ignores malformed knowledge-base events without ending the chat', async () => {
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 'csrf-1', headerName: 'X-CSRF' });
      }
      const body = [
        'event: kb_trace\ndata: not-json\n\n',
        'event: kb_sources\ndata: not-json\n\n',
        'event: delta\ndata: hi\n\n',
        'event: done\ndata: OK\n\n',
      ].join('');
      return new Response(body, { status: 200 });
    });
    const onKbTrace = vi.fn();
    const onKbSources = vi.fn();
    const onDone = vi.fn();

    const failure = await streamAiChat(
      { prompt: 'hello' },
      { onDelta: () => {}, onDone, onKbTrace, onKbSources },
    );

    expect(failure).toBeNull();
    expect(onKbTrace).not.toHaveBeenCalled();
    expect(onKbSources).not.toHaveBeenCalled();
    expect(onDone).toHaveBeenCalledWith('OK');
  });

  it('sends the selected dataset ids and the kb search flag unchanged', async () => {
    const failure = await streamAiChat(
      { prompt: 'hello', datasetIds: ['ds-1', 'ds-2'], kbSearch: true },
      { onDelta: () => {}, onDone: () => {} },
    );

    expect(failure).toBeNull();
    const [url, init] = vi.mocked(fetch).mock.calls[1] as [string, RequestInit];
    expect(url).toBe('/api/v1/ai/chat');
    expect(JSON.parse(String(init?.body))).toMatchObject({
      prompt: 'hello',
      datasetIds: ['ds-1', 'ds-2'],
      kbSearch: true,
    });
  });

  it('answers a stream that outlives its deadline like an unreachable control plane', async () => {
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 'csrf-1', headerName: 'X-CSRF' });
      }
      return new Response(new ReadableStream({ start() {} }), { status: 200 });
    });

    const failure = await streamAiChat(
      { prompt: 'hello' },
      { onDelta: () => {}, onDone: () => {}, timeoutMillis: 25 },
    );

    if (!isFailure(failure)) throw new Error('expected a timeout failure');
    expect(failure.kind).toBe('unreachable');
    expect(failure.detail).toEqual({ key: 'failure.timeoutDetail', params: { timeout: '25' } });
  });
});
