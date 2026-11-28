import type { PipelineDependency, PipelineStageWrite } from '../../api/api';

export const GRAPH_NODE_WIDTH = 184;
export const GRAPH_NODE_HEIGHT = 64;
export const GRAPH_COLUMN_GAP = 72;
export const GRAPH_ROW_GAP = 32;

export type GraphPoint = { x: number; y: number };

export type GraphNode = GraphPoint & {
  id: string;
  stage: PipelineStageWrite;
};

export type GraphEdge = {
  id: string;
  from: string;
  to: string;
  when?: string;
};

export type GraphValidationIssue = {
  level: 'error' | 'warning';
  stageKey?: string;
  message: string;
};

export function graphNodes(stages: PipelineStageWrite[]): GraphNode[] {
  return stages.map((stage) => ({ id: stage.stageKey, stage, x: 0, y: 0 }));
}

export function graphEdges(stages: PipelineStageWrite[]): GraphEdge[] {
  return stages.flatMap((stage) =>
    (stage.dependsOn ?? []).map((dependency) => ({
      id: `${dependency.stageKey}->${stage.stageKey}`,
      from: dependency.stageKey,
      to: stage.stageKey,
      when: dependency.when,
    })),
  );
}

export function layoutGraph(stages: PipelineStageWrite[]): GraphNode[] {
  const byKey = new Map(stages.map((stage) => [stage.stageKey, stage]));
  const indegree = new Map(stages.map((stage) => [stage.stageKey, 0]));
  const outgoing = new Map(stages.map((stage) => [stage.stageKey, [] as string[]]));
  for (const stage of stages) {
    for (const dependency of stage.dependsOn ?? []) {
      if (!byKey.has(dependency.stageKey)) continue;
      indegree.set(stage.stageKey, (indegree.get(stage.stageKey) ?? 0) + 1);
      outgoing.get(dependency.stageKey)?.push(stage.stageKey);
    }
  }

  const ranks = new Map<string, number>();
  const queue = stages
    .filter((stage) => indegree.get(stage.stageKey) === 0)
    .map((stage) => stage.stageKey);
  for (const key of queue) ranks.set(key, 0);
  for (let cursor = 0; cursor < queue.length; cursor += 1) {
    const key = queue[cursor];
    if (key === undefined) continue;
    for (const target of outgoing.get(key) ?? []) {
      ranks.set(target, Math.max(ranks.get(target) ?? 0, (ranks.get(key) ?? 0) + 1));
      const next = (indegree.get(target) ?? 1) - 1;
      indegree.set(target, next);
      if (next === 0) queue.push(target);
    }
  }

  let cycleRank = Math.max(0, ...ranks.values()) + 1;
  for (const stage of stages) {
    if (!ranks.has(stage.stageKey)) {
      ranks.set(stage.stageKey, cycleRank);
      cycleRank += 1;
    }
  }

  const columns = new Map<number, PipelineStageWrite[]>();
  for (const stage of stages) {
    const rank = ranks.get(stage.stageKey) ?? 0;
    const column = columns.get(rank) ?? [];
    column.push(stage);
    columns.set(rank, column);
  }
  const nodes: GraphNode[] = [];
  for (const [rank, column] of [...columns.entries()].sort(([left], [right]) => left - right)) {
    column.sort(
      (left, right) =>
        left.positionIndex - right.positionIndex || left.stageKey.localeCompare(right.stageKey),
    );
    column.forEach((stage, row) => {
      nodes.push({
        id: stage.stageKey,
        stage,
        x: rank * (GRAPH_NODE_WIDTH + GRAPH_COLUMN_GAP),
        y: row * (GRAPH_NODE_HEIGHT + GRAPH_ROW_GAP),
      });
    });
  }
  return nodes;
}

export function reconcileLayout(stages: PipelineStageWrite[], current: GraphNode[]): GraphNode[] {
  const previous = new Map(current.map((node) => [node.id, node]));
  const layout = layoutGraph(stages);
  return layout.map((node) => {
    const old = previous.get(node.id);
    return old ? { ...node, x: old.x, y: old.y } : node;
  });
}

export function validateGraph(stages: PipelineStageWrite[]): GraphValidationIssue[] {
  const issues: GraphValidationIssue[] = [];
  const keys = new Set<string>();
  for (const stage of stages) {
    if (!/^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/.test(stage.stageKey)) {
      issues.push({
        level: 'error',
        stageKey: stage.stageKey,
        message: `Invalid stage key: ${stage.stageKey || '(empty)'}`,
      });
    }
    if (keys.has(stage.stageKey)) {
      issues.push({
        level: 'error',
        stageKey: stage.stageKey,
        message: `Duplicate stage key: ${stage.stageKey}`,
      });
    }
    keys.add(stage.stageKey);
  }
  for (const stage of stages) {
    for (const dependency of stage.dependsOn ?? []) {
      if (dependency.stageKey === stage.stageKey) {
        issues.push({
          level: 'error',
          stageKey: stage.stageKey,
          message: `${stage.stageKey} depends on itself`,
        });
      } else if (!keys.has(dependency.stageKey)) {
        issues.push({
          level: 'error',
          stageKey: stage.stageKey,
          message: `${stage.stageKey} depends on missing stage ${dependency.stageKey}`,
        });
      }
    }
  }
  if (findCycle(stages)) {
    issues.push({ level: 'error', message: 'Dependency cycle detected' });
  }
  return issues;
}

export function findCycle(stages: PipelineStageWrite[]): string[] | null {
  const visiting = new Set<string>();
  const visited = new Set<string>();
  const path: string[] = [];
  const byKey = new Map(stages.map((stage) => [stage.stageKey, stage]));
  const visit = (key: string): string[] | null => {
    if (visiting.has(key)) return [...path.slice(path.indexOf(key)), key];
    if (visited.has(key) || !byKey.has(key)) return null;
    visiting.add(key);
    path.push(key);
    for (const dependency of byKey.get(key)?.dependsOn ?? []) {
      const cycle = visit(dependency.stageKey);
      if (cycle) return cycle;
    }
    path.pop();
    visiting.delete(key);
    visited.add(key);
    return null;
  };
  for (const stage of stages) {
    const cycle = visit(stage.stageKey);
    if (cycle) return cycle;
  }
  return null;
}

export function criticalPath(stages: PipelineStageWrite[]): string[] {
  const byKey = new Map(stages.map((stage) => [stage.stageKey, stage]));
  const memo = new Map<string, string[]>();
  const from = (key: string): string[] => {
    const cached = memo.get(key);
    if (cached) return cached;
    let best: string[] = [];
    for (const dependency of byKey.get(key)?.dependsOn ?? []) {
      const candidate = from(dependency.stageKey);
      if (candidate.length > best.length) best = candidate;
    }
    const result = [...best, key];
    memo.set(key, result);
    return result;
  };
  let longest: string[] = [];
  for (const stage of stages) {
    const candidate = from(stage.stageKey);
    if (candidate.length > longest.length) longest = candidate;
  }
  return longest;
}

export function dependencyMap(stages: PipelineStageWrite[]): Map<string, PipelineDependency[]> {
  return new Map(stages.map((stage) => [stage.stageKey, stage.dependsOn ?? []]));
}

export function cloneStagesForInsertion(
  stages: PipelineStageWrite[],
  reservedKeys: Set<string>,
): PipelineStageWrite[] {
  const mapping = new Map<string, string>();
  const assigned = new Set<string>();
  for (const stage of stages) {
    let suffix = 2;
    let key = `${stage.stageKey}-${suffix}`;
    while (reservedKeys.has(key) || assigned.has(key)) key = `${stage.stageKey}-${++suffix}`;
    mapping.set(stage.stageKey, key);
    assigned.add(key);
    reservedKeys.add(key);
  }
  return stages.map((stage, index) => ({
    ...structuredClone(stage),
    stageKey: mapping.get(stage.stageKey) ?? stage.stageKey,
    positionIndex: index,
    dependsOn: (stage.dependsOn ?? [])
      .map((dependency) => {
        const stageKey = mapping.get(dependency.stageKey);
        return stageKey ? { ...dependency, stageKey } : null;
      })
      .filter((dependency): dependency is PipelineDependency => dependency !== null),
  }));
}

export function diffStageKeys(before: PipelineStageWrite[], after: PipelineStageWrite[]): string[] {
  const oldStages = new Map(before.map((stage) => [stage.stageKey, JSON.stringify(stage)]));
  const newStages = new Map(after.map((stage) => [stage.stageKey, JSON.stringify(stage)]));
  return [...new Set([...oldStages.keys(), ...newStages.keys()])]
    .filter((key) => oldStages.get(key) !== newStages.get(key))
    .sort();
}
