// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { call, type Failure } from '../core';
import { readOrFail, runPath } from './codec';

export interface PipelineArtifactView {
  id: string;
  stageRunId: string;
  attempt: number;
  buildRunId: string;
  configId: string;
  buildNo: number;
  runnerId: string;
  artifactRoot: string;
  manifestPath: string;
  manifestSha256: string;
  fileCount: number;
  totalBytes: number;
  expiresAtEpochMillis: number | null;
  status: 'AVAILABLE' | 'EXPIRED';
}

export interface PipelineManifestEntry {
  name: string;
  kind: string;
  sizeBytes: number;
}

export interface PipelineManifestView {
  entries: PipelineManifestEntry[];
  nextAfterPath: string | null;
  hasMore: boolean;
}

export async function listPipelineArtifacts(
  id: string,
  stageRunId?: string,
  attempt?: number,
): Promise<PipelineArtifactView[] | Failure> {
  const query = new URLSearchParams();
  if (stageRunId) query.set('stageRunId', stageRunId);
  if (attempt !== undefined) query.set('attempt', String(attempt));
  const suffix = query.size > 0 ? `?${query}` : '';
  const response = await call(`${runPath(id)}/artifacts${suffix}`);
  return readOrFail<PipelineArtifactView[] | Failure>(response);
}

export async function getPipelineManifest(
  id: string,
  artifactId: string,
  afterPath?: string,
  limit = 100,
): Promise<PipelineManifestView | Failure> {
  const query = new URLSearchParams({ limit: String(limit) });
  if (afterPath) query.set('afterPath', afterPath);
  const response = await call(`${runPath(id)}/artifacts/${artifactId}/manifest?${query}`);
  return readOrFail<PipelineManifestView | Failure>(response);
}

export async function downloadPipelineArtifact(
  id: string,
  artifactId: string,
  path: string,
): Promise<{ blob: Blob; filename: string } | Failure> {
  const response = await call(
    `${runPath(id)}/artifacts/${artifactId}/download?path=${encodeURIComponent(path)}`,
    undefined,
    { timeoutMillis: 0 },
  );
  return readOrFail<{ blob: Blob; filename: string }>(response, async (ok) => {
    const disposition = ok.headers.get('Content-Disposition') ?? '';
    const named = /filename="([^"]+)"/.exec(disposition);
    return { blob: await ok.blob(), filename: named?.[1] ?? path };
  });
}
