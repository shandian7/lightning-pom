import { describe, expect, it } from 'vitest';
import type { PipelineStageWrite } from '../../api/api';
import {
  cloneStagesForInsertion,
  criticalPath,
  diffStageKeys,
  findCycle,
  layoutGraph,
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

  it('keeps cyclic graphs renderable while validation rejects them', () => {
    const stages = [stage('a', [{ stageKey: 'b' }]), stage('b', [{ stageKey: 'a' }])];
    expect(findCycle(stages)).toEqual(['a', 'b', 'a']);
    expect(validateGraph(stages).some((issue) => issue.message.includes('cycle'))).toBe(true);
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
});
