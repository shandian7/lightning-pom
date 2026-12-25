// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it } from 'vitest';
import type { PipelineStageWrite } from '../../api/api';
import {
  cloneStagesForInsertion,
  criticalPath,
  diffStageKeys,
  findCycle,
  isTerminalEdgeWhen,
  layoutGraph,
  reconcileLayout,
  removeDependency,
  setDependencyWhen,
  stageBadges,
  stageSummary,
  validateGraph,
} from './graphModel';

function stage(
  stageKey: string,
  dependsOn: PipelineStageWrite['dependsOn'] = [],
): PipelineStageWrite {
  return {
    stageKey,
    kind: 'BUILD',
    positionIndex: 0,
    config: {},
    dependsOn,
  };
}

describe('pipeline graph model', () => {
  it('lays out ranks left to right and keeps deterministic row order', () => {
    const nodes = layoutGraph([
      stage('deploy', [{ stageKey: 'test' }]),
      stage('build'),
      stage('test', [{ stageKey: 'build' }]),
      stage('lint', [{ stageKey: 'build' }]),
    ]);
    expect(nodes.map((node) => node.id)).toEqual(['build', 'lint', 'test', 'deploy']);
    expect(nodes.map((node) => node.x)).toEqual([0, 256, 256, 512]);
    expect(nodes.map((node) => node.y)).toEqual([0, 0, 96, 0]);
  });

  it('keeps dragged positions when only stage config changes', () => {
    const current = layoutGraph([stage('build'), stage('test', [{ stageKey: 'build' }])]);
    const first = current[0];
    if (first === undefined) throw new Error('missing build node');
    current[0] = { ...first, x: 999, y: 888 };
    const changed: PipelineStageWrite[] = [
      { ...stage('build'), config: { buildConfigId: 'cfg-1' } },
      stage('test', [{ stageKey: 'build' }]),
    ];
    const next = reconcileLayout(changed, current);
    expect(next[0]?.x).toBe(999);
    expect(next[0]?.y).toBe(888);
    expect(next[0]?.stage.config).toEqual({ buildConfigId: 'cfg-1' });
    expect(reconcileLayout([...changed, stage('deploy')], next)).toHaveLength(3);
  });

  it('keeps cyclic graphs renderable while validation rejects them', () => {
    const stages = [stage('a', [{ stageKey: 'b' }]), stage('b', [{ stageKey: 'a' }])];
    expect(findCycle(stages)).toEqual(['a', 'b', 'a']);
    expect(
      validateGraph(stages).some((issue) => issue.message === 'pipelines.graph.validation.cycle'),
    ).toBe(true);
    expect(layoutGraph(stages)).toHaveLength(2);
  });

  it('reports duplicate, missing and self dependencies', () => {
    const issues = validateGraph([
      stage('same'),
      stage('same'),
      stage('self', [{ stageKey: 'self' }]),
      stage('broken', [{ stageKey: 'missing' }]),
    ]);
    expect(issues.filter((issue) => issue.level === 'error')).toHaveLength(4);
  });

  it('flags an implicit join only when independent branches reconverge', () => {
    const implicit = [
      stage('a'),
      stage('b'),
      stage('joined', [{ stageKey: 'a' }, { stageKey: 'b' }]),
    ];
    const key = 'pipelines.graph.validation.implicitJoin';
    expect(validateGraph(implicit).filter((issue) => issue.message === key)).toHaveLength(1);

    const explicit = implicit.map((item, index) =>
      index === 2
        ? { ...item, join: { mode: 'ALL' as const, quorum: null, cancelRemaining: false } }
        : item,
    );
    expect(validateGraph(explicit).filter((issue) => issue.message === key)).toHaveLength(0);

    const chained = [
      stage('a'),
      stage('b', [{ stageKey: 'a' }]),
      stage('joined', [{ stageKey: 'a' }, { stageKey: 'b' }]),
    ];
    expect(validateGraph(chained).filter((issue) => issue.message === key)).toHaveLength(0);
  });

  it('finds the longest dependency path', () => {
    expect(
      criticalPath([
        stage('a'),
        stage('b', [{ stageKey: 'a' }]),
        stage('c', [{ stageKey: 'b' }]),
        stage('d'),
      ]),
    ).toEqual(['a', 'b', 'c']);
  });

  it('clones a subgraph with unique keys and remapped internal dependencies', () => {
    const cloned = cloneStagesForInsertion(
      [
        stage('build'),
        stage('test', [{ stageKey: 'build' }]),
        stage('notify', [{ stageKey: 'outside' }]),
      ],
      new Set(['build']),
    );
    expect(cloned.map((row) => row.stageKey)).toEqual(['build-2', 'test-2', 'notify-2']);
    expect(cloned[1]?.dependsOn).toEqual([{ stageKey: 'build-2' }]);
    expect(cloned[2]?.dependsOn).toEqual([]);
  });

  it('reports added removed and changed stage keys', () => {
    expect(diffStageKeys([stage('a'), stage('b')], [stage('b'), stage('c')])).toEqual(['a', 'c']);
    expect(diffStageKeys([stage('a')], [stage('a', [{ stageKey: 'b' }])])).toEqual(['a']);
  });

  it('rewrites and removes a single dependency edge without touching others', () => {
    const stages = [
      stage('build'),
      stage('lint', [{ stageKey: 'build', when: 'SUCCESS' }]),
      stage('deploy', [
        { stageKey: 'build', when: 'SUCCESS' },
        { stageKey: 'lint', when: 'ALWAYS' },
      ]),
    ];
    expect(
      setDependencyWhen(stages, 'build', 'deploy', 'FAILURE').find(
        (row) => row.stageKey === 'deploy',
      )?.dependsOn,
    ).toEqual([
      { stageKey: 'build', when: 'FAILURE' },
      { stageKey: 'lint', when: 'ALWAYS' },
    ]);
    expect(
      setDependencyWhen(stages, 'build', 'deploy', 'PARTIAL').find((row) => row.stageKey === 'lint')
        ?.dependsOn,
    ).toEqual([{ stageKey: 'build', when: 'SUCCESS' }]);
    const removed = removeDependency(stages, 'build', 'deploy');
    expect(removed.find((row) => row.stageKey === 'deploy')?.dependsOn).toEqual([
      { stageKey: 'lint', when: 'ALWAYS' },
    ]);
    expect(removed.find((row) => row.stageKey === 'lint')?.dependsOn).toEqual([
      { stageKey: 'build', when: 'SUCCESS' },
    ]);
  });

  it('classifies terminal edge conditions', () => {
    for (const when of ['SUCCESS', 'FAILURE', 'PARTIAL', 'ANY_TERMINAL', 'ALWAYS']) {
      expect(isTerminalEdgeWhen(when)).toBe(true);
    }
    expect(isTerminalEdgeWhen('ON_SUCCESS')).toBe(false);
    expect(isTerminalEdgeWhen(null)).toBe(false);
    expect(isTerminalEdgeWhen(`\${build.status} == "SUCCEEDED"`)).toBe(false);
  });

  it('derives orchestration badges from a stage', () => {
    expect(stageBadges(stage('plain'))).toEqual([]);
    expect(
      stageBadges({
        ...stage('busy'),
        kind: 'APPROVAL',
        matrix: { axes: { os: ['linux'] }, maxInstances: 4, failureMode: 'ALL', collect: 'LIST' },
        retry: {
          maxAttempts: 3,
          backoff: 'FIXED',
          initialDelaySeconds: 5,
          maxDelaySeconds: 60,
          retryOn: ['FAILED'],
        },
        join: { mode: 'QUORUM', quorum: 2, cancelRemaining: true },
        concurrencyKey: 'deploy-lock',
        when: `\${params.canary}`,
      }),
    ).toEqual(['MATRIX', 'APPROVAL', 'RETRY', 'JOIN_QUORUM', 'LOCK', 'CONDITION']);
    expect(
      stageBadges({
        ...stage('looped'),
        repeat: { mode: 'WHILE', maxIterations: 8, maxParallel: 1, failureMode: 'ALL' },
      }),
    ).toEqual(['WHILE']);
  });

  it('summarises stage configuration for the canvas subtitle', () => {
    expect(stageSummary(stage('build', []))).toBe('');
    expect(stageSummary({ ...stage('build'), config: { buildConfigId: '1234567890abcd' } })).toBe(
      '12345678…',
    );
    expect(
      stageSummary({
        ...stage('release'),
        kind: 'RELEASE',
        config: {
          upstreamStageKeys: ['build-app', 'build-web'],
          targets: [{ agentId: 'a', rootId: 'r', path: '/p', replaceExisting: false }],
        },
      }),
    ).toBe('↑ build-app, build-web · 1 target');
    expect(
      stageSummary({
        ...stage('approve'),
        kind: 'APPROVAL',
        config: { approverIds: ['x', 'y'] },
      }),
    ).toBe('2 approvers');
  });
});
