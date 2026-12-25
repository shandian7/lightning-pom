// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { answered, call, classify, isFailure, jsonOrFail, type Failure } from './core';
import type { ApiCallPath } from './routes';

export interface UsageCurrent {
  agents: number;
  scripts: number;
  builds: number;
  transfers: number;
  alerts: number;
}

export interface UsageDay {
  day: string;
  builds: number;
  transfers: number;
  alerts: number;
}

export interface UsageView {
  current: UsageCurrent;
  timeline: UsageDay[];
}

export async function readUsage(days = 30): Promise<UsageView | Failure> {
  const response = await call(`/api/v1/ops/usage?days=${days}` as ApiCallPath);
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
  return body as UsageView;
}
