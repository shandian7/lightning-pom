// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { answered, classify, isFailure, jsonOrFail, type Failure } from '../core';
import type { ApiCallPath } from '../routes';

/**
 * The one shape every read in this group shares: a transport failure passes through untouched, a non-2xx is
 * classified from the answer the server actually sent, and a 2xx body is parsed. Callers that need the body
 * for more than a cast (a blob download reads its Content-Disposition) hand in their own parse.
 */
export async function readOrFail<T>(
  response: Response | Failure,
  parse?: (response: Response) => Promise<T> | T,
): Promise<T | Failure> {
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  const body = parse === undefined ? await jsonOrFail(response) : await parse(response);
  return body as T | Failure;
}

export function definitionPath(id: string): `/api/v1/pipelines/${string}` {
  return `/api/v1/pipelines/${id}` satisfies ApiCallPath;
}

export function runPath(id: string): `/api/v1/pipeline-runs/${string}` {
  return `/api/v1/pipeline-runs/${id}` satisfies ApiCallPath;
}

export function templatePath(id: string): ApiCallPath {
  return `/api/v1/pipeline-templates/${id}` as ApiCallPath;
}
