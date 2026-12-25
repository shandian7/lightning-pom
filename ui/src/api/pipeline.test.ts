// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  admitPipelineQueueItem,
  cancelPipelineRun,
  copyPipeline,
  createPipeline,
  createPipelineChain,
  createPipelineTemplateShare,
  approvePipelineTemplateShare,
  revokePipelineTemplateShare,
  listPipelineTemplateShares,
  instantiatePipelineTemplate,
  validatePipeline,
  upgradePipelineFormat,
  expirePipelineQueueItem,
  exportPipelineDefinition,
  importPipelineDefinition,
  rejectPipelineStage,
  approvePipelineApproval,
  rejectPipelineApproval,
  pausePipelineRun,
  resumePipelineRun,
  retryPipeline,
  savePipelineAsTemplate,
  deletePipelineCron,
  rotatePipelineHookSecret,
  deletePipelineHook,
  deletePipeline,
  deletePipelineChain,
  downloadPipelineArtifact,
  getPipeline,
  getPipelineLogs,
  getPipelineManifest,
  getPipelineRevision,
  getPipelineRun,
  listPipelineArtifacts,
  listPipelineChainEvents,
  listPipelineChains,
  listPipelineConcurrencyPolicies,
  listPipelineQueue,
  listPipelineRevisions,
  listPipelineRuns,
  listPipelineStages,
  listPipelines,
  restorePipelineRevision,
  rerunPipeline,
  retryPipelineStage,
  setPipelineEnabled,
  simulatePipeline,
  startPipeline,
  updatePipeline,
  updatePipelineChain,
  updatePipelineConcurrencyPolicy,
} from './pipeline';
import { isFailure } from './core';

const DEFINITION = {
  id: 'pipe-1',
  name: 'release',
  description: '',
  enabled: true,
  definitionVersion: 1,
  nextRunNo: 1,
  createdAtEpochMillis: 1,
  updatedAtEpochMillis: 2,
  stages: [],
};
const WRITE = { name: 'release', stages: [] };
const calls: { url: string; method: string; body: string | null }[] = [];
let answer: (url: string, init?: RequestInit) => Promise<Response>;

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

beforeEach(() => {
  calls.length = 0;
  answer = async (url) =>
    url === '/api/v1/csrf' ? json({ token: 'csrf', headerName: 'X-CSRF' }) : json(DEFINITION);
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string | URL, init?: RequestInit) => {
      const text = String(url);
      calls.push({
        url: text,
        method: init?.method ?? 'GET',
        body: init?.body ? String(init.body) : null,
      });
      return answer(text, init);
    }),
  );
});

afterEach(() => vi.unstubAllGlobals());

describe('pipeline reads', () => {
  it('builds list, detail, history, run, stage, log and artifact paths from the contract', async () => {
    answer = async (url) => {
      if (url.startsWith('/api/v1/pipelines?'))
        return json({ records: [], total: 0, size: 20, current: 1, pages: 0 });
      if (url.includes('/runs?')) return json({ records: [], nextBeforeRunNo: 0 });
      if (url.endsWith('/stages')) return json([]);
      if (url.includes('/logs?'))
        return json({ entries: [], nextSeq: 1, done: true, truncated: false });
      if (url.endsWith('/artifacts')) return json([]);
      if (url.includes('/manifest?'))
        return json({ entries: [], nextAfterPath: null, hasMore: false });
      return json(DEFINITION);
    };

    expect(await listPipelines(2, 30, 'rel', false)).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipelines?current=2&size=30&name=rel&enabled=false');
    expect(await getPipeline('pipe-1')).not.toHaveProperty('kind');
    expect(await listPipelineRuns('pipe-1', 7, 5)).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipelines/pipe-1/runs?limit=5&beforeRunNo=7');
    expect(await getPipelineRun('run-1')).not.toHaveProperty('kind');
    expect(await listPipelineStages('run-1')).not.toHaveProperty('kind');
    expect(await getPipelineLogs('run-1', 'stage-1', 9, 10)).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe(
      '/api/v1/pipeline-runs/run-1/stages/stage-1/logs?afterSeq=9&limit=10',
    );
    expect(await listPipelineArtifacts('run-1')).not.toHaveProperty('kind');
    expect(await getPipelineManifest('run-1', 'artifact-1', 'a/b', 20)).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe(
      '/api/v1/pipeline-runs/run-1/artifacts/artifact-1/manifest?limit=20&afterPath=a%2Fb',
    );
  });

  it('returns a classified pipeline conflict instead of parsing prose', async () => {
    answer = async (url) =>
      url === '/api/v1/csrf'
        ? json({ token: 'csrf', headerName: 'X-CSRF' })
        : json({ error: 'active run', code: 'PIPELINE_CONFLICT' }, 409);

    const failure = await startPipeline('pipe-1');
    expect(isFailure(failure)).toBe(true);
    if (isFailure(failure)) {
      expect(failure.code).toBe('PIPELINE_CONFLICT');
      expect(failure.detail).toEqual({ key: 'failure.code.pipelineConflict' });
    }
  });

  it('turns a rejected fetch into an unreachable Failure', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(() => Promise.reject(new TypeError('offline'))),
    );
    const failure = await getPipeline('pipe-1');
    expect(isFailure(failure)).toBe(true);
    if (isFailure(failure)) expect(failure.kind).toBe('unreachable');
  });
});

describe('pipeline writes', () => {
  it('uses a fresh CSRF key and the generated request-body fields', async () => {
    expect(await createPipeline(WRITE)).not.toHaveProperty('kind');
    expect(await updatePipeline('pipe-1', WRITE)).not.toHaveProperty('kind');
    expect(await setPipelineEnabled('pipe-1', false)).not.toHaveProperty('kind');
    expect(await copyPipeline('pipe-1', 'copy')).not.toHaveProperty('kind');
    expect(await deletePipeline('pipe-1')).toBe(true);
    expect(await startPipeline('pipe-1', 'idem-1')).not.toHaveProperty('kind');
    expect(await cancelPipelineRun('run-1')).not.toHaveProperty('kind');
    expect(await rerunPipeline('run-1', true, 'idem-2')).not.toHaveProperty('kind');

    const writes = calls.filter((call) => call.method !== 'GET');
    expect(writes.map((call) => call.method)).toEqual([
      'POST',
      'PUT',
      'PATCH',
      'POST',
      'DELETE',
      'POST',
      'POST',
      'POST',
    ]);
    expect(calls.filter((call) => call.url === '/api/v1/csrf')).toHaveLength(8);
    expect(writes.find((call) => call.url === '/api/v1/pipelines')?.body).toContain(
      '"name":"release"',
    );
    expect(writes.find((call) => call.url.endsWith('/copy'))?.body).toBe('{"name":"copy"}');
    expect(writes.find((call) => call.url.endsWith('/runs'))?.body).toBe(
      '{"triggerSource":"MANUAL","idempotencyKey":"idem-1"}',
    );
    expect(writes.find((call) => call.url.endsWith('/rerun'))?.body).toBe(
      '{"useCurrentDefinition":true,"idempotencyKey":"idem-2"}',
    );
  });

  it('calls revision, simulation and dry-run routes with generated request fields', async () => {
    answer = async (url) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.includes('/revisions?'))
        return json({ records: [], total: 0, current: 1, size: 20, pages: 0 });
      if (url.endsWith('/revisions/2'))
        return json({ definitionId: 'pipe-1', version: 2, definitionSnapshot: {} });
      if (url.endsWith('/simulate'))
        return json({ simulationId: 'sim-1', readyWaves: [], warnings: [], errors: [] });
      return json(DEFINITION);
    };

    expect(await listPipelineRevisions('pipe-1', 2, 10, 3)).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe(
      '/api/v1/pipelines/pipe-1/revisions?current=2&size=10&beforeVersion=3',
    );
    expect(await getPipelineRevision('pipe-1', 2)).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipelines/pipe-1/revisions/2');
    expect(await restorePipelineRevision('pipe-1', 2, undefined, 'rollback')).not.toHaveProperty(
      'kind',
    );
    expect(calls.at(-1)?.body).toBe('{"changeSummary":"rollback"}');
    expect(
      await simulatePipeline('pipe-1', { statuses: { build: 'FAILED' }, dryRun: true }),
    ).not.toHaveProperty('kind');
    expect(calls.at(-1)?.body).toBe('{"statuses":{"build":"FAILED"},"dryRun":true}');
    expect(await startPipeline('pipe-1', undefined, undefined, 5, true)).not.toHaveProperty('kind');
    expect(calls.at(-1)?.body).toBe('{"triggerSource":"MANUAL","dryRun":true}');
  });

  it('uses the generated chain routes and request fields', async () => {
    const chain = {
      id: 'chain-1',
      upstreamDefinitionId: 'pipe-1',
      downstreamDefinitionId: 'pipe-2',
      downstreamDefinitionVersion: null,
      parameterMapping: { env: 'params.env' },
      onStatus: 'SUCCEEDED',
      whenExpression: null,
      onBusy: 'QUEUE',
      queueTtlSeconds: 120,
      enabled: true,
      createdAtEpochMillis: 1,
      updatedAtEpochMillis: 2,
    };
    answer = async (url) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.endsWith('/chain-events?current=2&size=5'))
        return json({ records: [], total: 0, current: 2, size: 5, pages: 0 });
      if (url.endsWith('/chains?current=2&size=5'))
        return json({ records: [chain], total: 1, current: 2, size: 5, pages: 1 });
      return json(chain);
    };

    expect(await listPipelineChains('pipe-1', 2, 5)).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipelines/pipe-1/chains?current=2&size=5');
    expect(
      await createPipelineChain('pipe-1', {
        downstreamDefinitionId: 'pipe-2',
        parameterMapping: { env: 'params.env' },
        onBusy: 'QUEUE',
      }),
    ).not.toHaveProperty('kind');
    expect(calls.at(-1)?.body).toBe(
      '{"downstreamDefinitionId":"pipe-2","parameterMapping":{"env":"params.env"},"onBusy":"QUEUE"}',
    );
    expect(await updatePipelineChain('chain-1', { enabled: false })).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipeline-chains/chain-1');
    expect(calls.at(-1)?.body).toBe('{"enabled":false}');
    expect(await deletePipelineChain('chain-1')).toBe(true);
    expect(await listPipelineChainEvents('run-1', 2, 5)).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipeline-runs/run-1/chain-events?current=2&size=5');
  });

  it('reads the admission queue and updates policies through the platform routes', async () => {
    answer = async (url) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.startsWith('/api/v1/pipeline-admin/queue?'))
        return json({ records: [], total: 0, size: 10, current: 2, pages: 0 });
      if (url.startsWith('/api/v1/pipeline-admin/limits?'))
        return json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
      return json({ id: 'queue-1', state: 'ADMITTED' });
    };

    expect(await listPipelineQueue('tenant-1', 'WAITING', 2, 10)).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe(
      '/api/v1/pipeline-admin/queue?current=2&size=10&tenantId=tenant-1&state=WAITING',
    );
    expect(await admitPipelineQueueItem('queue-1', 'approved')).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipeline-admin/queue/queue-1/admit');
    expect(calls.at(-1)?.body).toBe('{"reason":"approved"}');
    expect(await expirePipelineQueueItem('queue-1', 'stale')).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipeline-admin/queue/queue-1/expire');
    expect(await listPipelineConcurrencyPolicies(1, 10)).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipeline-admin/limits?current=1&size=10');
    expect(
      await updatePipelineConcurrencyPolicy({
        scope: 'TENANT',
        scopeKey: 'tenant-1',
        tenantId: 'tenant-1',
        maxActiveRuns: 20,
        maxActiveStages: 40,
        weight: 2,
        expectedVersion: 3,
      }),
    ).not.toHaveProperty('kind');
    expect(calls.at(-1)?.method).toBe('PUT');
    expect(calls.at(-1)?.body).toBe(
      '{"scope":"TENANT","scopeKey":"tenant-1","tenantId":"tenant-1","maxActiveRuns":20,"maxActiveStages":40,"weight":2,"expectedVersion":3}',
    );
  });

  it('retries one stage instance with a generated idempotency key', async () => {
    answer = async (url) =>
      url === '/api/v1/csrf'
        ? json({ token: 'csrf', headerName: 'X-CSRF' })
        : json({ runId: 'run-1', stageRunId: 'stage-1', attempt: 2 }, 202);

    expect(
      await retryPipelineStage('run-1', 'stage-1', 'instance-1', 'agent-1'),
    ).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipeline-runs/run-1/stages/stage-1/retry');
    const body = JSON.parse(calls.at(-1)?.body ?? '{}') as Record<string, unknown>;
    expect(body.instanceKey).toBe('instance-1');
    expect(body.targetKey).toBe('agent-1');
    expect(String(body.idempotencyKey)).toMatch(/^[0-9a-f-]{36}$/);
  });

  it('sends portable bindings and manages the template share lifecycle', async () => {
    answer = async (url) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.startsWith('/api/v1/pipeline-template-shares?'))
        return json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
      return json({ id: 'pipeline-new' }, 201);
    };

    expect(
      await instantiatePipelineTemplate(
        'template-1',
        'copy',
        true,
        [
          {
            placeholder: '{{resource:build.buildConfigId}}',
            resourceType: 'BUILD_CONFIG',
            resourceId: 'config-1',
          },
        ],
        { env: 'prod' },
      ),
    ).not.toHaveProperty('kind');
    expect(JSON.parse(calls.at(-1)?.body ?? '{}')).toEqual({
      name: 'copy',
      enabled: true,
      resourceBindings: [
        {
          placeholder: '{{resource:build.buildConfigId}}',
          resourceType: 'BUILD_CONFIG',
          resourceId: 'config-1',
        },
      ],
      parameterValues: { env: 'prod' },
    });

    expect(
      await createPipelineTemplateShare('template-1', {
        granteeTenantId: 'tenant-2',
        scopes: ['READ', 'INSTANTIATE'],
      }),
    ).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipeline-templates/template-1/shares');
    expect(await approvePipelineTemplateShare('share-1')).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipeline-template-shares/share-1/approve');
    expect(await revokePipelineTemplateShare('share-1')).not.toHaveProperty('kind');
    expect(calls.at(-1)?.url).toBe('/api/v1/pipeline-template-shares/share-1/revoke');
    expect(await listPipelineTemplateShares('INBOUND', 'APPROVED', 2, 5)).not.toHaveProperty(
      'kind',
    );
    expect(calls.at(-1)?.url).toBe(
      '/api/v1/pipeline-template-shares?direction=INBOUND&current=2&size=5&state=APPROVED',
    );
  });

  it('covers the remaining definition, approval, run and trigger writes', async () => {
    answer = async (url, init) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.includes('/export?'))
        return new Response('{}', {
          headers: { 'Content-Disposition': 'attachment; filename="pipeline.json"' },
        });
      if (init?.method === 'DELETE') return new Response(null, { status: 204 });
      return json(DEFINITION);
    };

    expect(await validatePipeline('pipe-1', WRITE)).not.toHaveProperty('kind');
    expect(await upgradePipelineFormat('pipe-1', 2)).not.toHaveProperty('kind');
    expect(await exportPipelineDefinition('pipe-1')).not.toHaveProperty('kind');
    expect(
      await importPipelineDefinition(
        new File(['{}'], 'pipeline.json', { type: 'application/json' }),
      ),
    ).not.toHaveProperty('kind');
    expect(await rejectPipelineStage('run-1', 'stage-1')).not.toHaveProperty('kind');
    expect(await approvePipelineApproval('run-1', 'approval-1')).not.toHaveProperty('kind');
    expect(await rejectPipelineApproval('run-1', 'approval-1')).not.toHaveProperty('kind');
    expect(await pausePipelineRun('run-1', 'maintenance')).not.toHaveProperty('kind');
    expect(await resumePipelineRun('run-1')).not.toHaveProperty('kind');
    expect(await retryPipeline('run-1')).not.toHaveProperty('kind');
    expect(await savePipelineAsTemplate('pipe-1', 'template')).not.toHaveProperty('kind');
    expect(await deletePipelineCron('pipe-1')).toBe(true);
    expect(await rotatePipelineHookSecret('pipe-1')).not.toHaveProperty('kind');
    expect(await deletePipelineHook('pipe-1')).toBe(true);
  });

  it('streams a named artifact download without a timeout', async () => {
    answer = async (url) =>
      url === '/api/v1/csrf'
        ? json({ token: 'csrf', headerName: 'X-CSRF' })
        : new Response('artifact', {
            status: 200,
            headers: { 'Content-Disposition': 'attachment; filename="app.jar"' },
          });

    const result = await downloadPipelineArtifact('run-1', 'artifact-1', 'dir/app.jar');
    expect(isFailure(result)).toBe(false);
    if (!isFailure(result)) {
      expect(result.filename).toBe('app.jar');
      expect(await result.blob.text()).toBe('artifact');
    }
    expect(calls.at(-1)?.url).toBe(
      '/api/v1/pipeline-runs/run-1/artifacts/artifact-1/download?path=dir%2Fapp.jar',
    );
  });
});
