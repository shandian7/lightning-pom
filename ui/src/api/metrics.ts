// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * One machine's resource history.
 *
 * <p>The read is windowed by epoch milliseconds and returns points at the requested resolution; the console
 * asks for 5-minute buckets. A metric the host could not report is absent from a point rather than zero.
 */

import { answered, call, classify, isFailure, jsonOrFail, type Failure } from './core';

export type MetricStep = 'raw' | '5m';

export type MetricKind = 'CPU' | 'LOAD1' | 'LOAD5' | 'LOAD15' | 'MEMORY' | 'DISK' | 'PROCESS_COUNT';

export interface MetricValueView {
  metric: MetricKind;
  avg: number;
  max: number;
  min: number;
  sampleCount: number;
}

export interface MetricPointView {
  atEpochMillis: number;
  metrics: MetricValueView[];
}

export interface MetricHistoryView {
  agentId: string;
  step: MetricStep;
  fromEpochMillis: number;
  toEpochMillis: number;
  points: MetricPointView[];
}

/** One window of history. Both ends are inclusive; the server owns the window and point-count rules. */
export async function readMetricHistory(
  agentId: string,
  from: number,
  to: number,
  step: MetricStep = '5m',
): Promise<MetricHistoryView | Failure> {
  const response = await call(
    `/api/v1/agents/${encodeURIComponent(agentId)}/metrics/history?from=${from}&to=${to}&step=${step}`,
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as MetricHistoryView;
}
