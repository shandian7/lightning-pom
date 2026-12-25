// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { PipelineGraphEdge, PipelineGraphNode, PipelineGraphView } from '../../api/api';
import type { MessageKey } from '../../i18n/i18n';
import { t } from '../../i18n/i18n';
import { formatDuration } from '../../utils/time';
import { isTerminalEdgeWhen } from './graphModel';
import type { CanvasNode } from './PipelineGraphCanvas';
import { runStatusKey, stageKindKey } from './i18n/labels';

export function layoutRunGraph(
  graph: PipelineGraphView,
  expanded: Set<string>,
  visiblePositions: Set<number> | null,
): { nodes: CanvasNode[]; instanceCounts: Map<string, number> } {
  const columns = new Map<number, PipelineGraphNode[]>();
  for (const node of graph.nodes) {
    if (visiblePositions && !visiblePositions.has(node.positionIndex)) continue;
    const rows = columns.get(node.positionIndex) ?? [];
    rows.push(node);
    columns.set(node.positionIndex, rows);
  }
  const instanceCounts = new Map<string, number>();
  for (const node of graph.nodes) {
    if (node.parentId) {
      instanceCounts.set(node.parentId, (instanceCounts.get(node.parentId) ?? 0) + 1);
    }
  }
  const nodes: CanvasNode[] = [];
  for (const [position, rows] of [...columns.entries()].sort(([left], [right]) => left - right)) {
    rows.sort((left, right) => {
      if (left.parentId === right.parentId) return left.instanceIndex - right.instanceIndex;
      return left.parentId ? 1 : -1;
    });
    const rendered = rows.filter((node) => !node.parentId || expanded.has(node.parentId));
    rendered.forEach((node, row) => {
      const blocked =
        node.blockingReason != null &&
        node.status !== 'RUNNING' &&
        node.status !== 'SUCCEEDED' &&
        node.status !== 'WAITING_APPROVAL';
      const badges = [];
      if (!node.parentId && (instanceCounts.get(node.id) ?? 0) > 0) {
        badges.push('INSTANCES');
      }
      if (node.status === 'WAITING_APPROVAL') badges.push('APPROVAL');
      if (node.currentAttempt > 1) badges.push('RETRY');
      if (node.subRunId) badges.push('SUB');
      nodes.push({
        id: node.id,
        x: position * 256 + (node.parentId ? 28 : 0),
        y: row * 96,
        title: node.stageKey,
        subtitle: node.parentId
          ? `${t('pipelines.instance')} ${node.instanceIndex} · ${t(runStatusKey(node.status))}`
          : `${t(stageKindKey(node.kind))} · ${t(runStatusKey(node.status))}`,
        status: node.status,
        parentId: node.parentId,
        badges,
        blocked,
        tooltip: [
          `${node.stageKey} · ${t(stageKindKey(node.kind))} · ${t(runStatusKey(node.status))}`,
          node.durationMillis !== null ? formatDuration(node.durationMillis) : null,
          node.blockingReason ? translateBlocking(node.blockingReason) : null,
          !node.parentId && (instanceCounts.get(node.id) ?? 0) > 0
            ? t('pipelines.graph.instanceCount', {
                count: instanceCounts.get(node.id) ?? 0,
              })
            : null,
        ]
          .filter(Boolean)
          .join(' · '),
      });
    });
  }
  return { nodes, instanceCounts };
}

export function translateBlocking(token: string): string {
  if (!token) return '';
  return t(`pipelines.graph.block.${token}` as MessageKey);
}

export function edgeLabel(edge: PipelineGraphEdge): string {
  return edge.when;
}

export function whenLabel(when: string): string {
  return isTerminalEdgeWhen(when) ? t(`pipelines.graph.when.${when}` as MessageKey) : when;
}
