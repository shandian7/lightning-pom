// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import type { PipelineStageWrite } from '../../api/api';
import { layoutGraph } from './graphModel';
import { PipelineGraphEditor } from './PipelineGraphEditor';

afterEach(cleanup);

// §17.11.1 acceptance: the editor must stay interactive at 100 nodes / 512 edges.
// The generator stops adding edges once 512 are reached, so the count is exact.
function acceptanceGraph(): PipelineStageWrite[] {
  const stages: PipelineStageWrite[] = [];
  let edges = 0;
  for (let i = 0; i < 100; i += 1) {
    const dependsOn: Array<{ stageKey: string; when: string }> = [];
    for (let d = Math.max(0, i - 6); d < i && edges < 512; d += 1) {
      dependsOn.push({ stageKey: `stage-${d}`, when: 'SUCCESS' });
      edges += 1;
    }
    stages.push({
      stageKey: `stage-${i}`,
      kind: 'BUILD',
      positionIndex: i,
      config: {},
      dependsOn,
    });
  }
  return stages;
}

describe('pipeline graph editor performance acceptance', () => {
  it('lays out and renders 100 nodes / 512 edges within the budget', () => {
    const stages = acceptanceGraph();
    expect(stages).toHaveLength(100);
    expect(stages.reduce((sum, row) => sum + (row.dependsOn?.length ?? 0), 0)).toBe(512);

    const layoutStart = performance.now();
    const nodes = layoutGraph(stages);
    expect(nodes).toHaveLength(100);
    expect(performance.now() - layoutStart).toBeLessThan(1000);

    const renderStart = performance.now();
    const { container } = render(
      <PipelineGraphEditor stages={stages} onChange={() => {}} onInspect={() => {}} />,
    );
    expect(container.querySelectorAll('.pipeline-graph-node')).toHaveLength(100);
    expect(performance.now() - renderStart).toBeLessThan(2000);
  });
});
