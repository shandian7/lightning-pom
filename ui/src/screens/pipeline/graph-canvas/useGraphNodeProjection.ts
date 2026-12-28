// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useMemo } from 'react';
import type { GraphPoint } from '../graphModel';
import type { CanvasNode } from './types';

/** Node lookup maps overlaid with the in-flight drag preview, and the display accessor over them. */
export function useGraphNodeProjection(nodes: CanvasNode[], preview: Record<string, GraphPoint>) {
  const nodeById = useMemo(() => new Map(nodes.map((node) => [node.id, node])), [nodes]);
  const previewNodes = useMemo(() => {
    const moved = new Map<string, CanvasNode>();
    for (const [id, position] of Object.entries(preview)) {
      const node = nodeById.get(id);
      if (node) moved.set(id, { ...node, ...position });
    }
    return moved;
  }, [nodeById, preview]);
  const visibleNodes = useMemo(
    () => nodes.map((base) => previewNodes.get(base.id) ?? base),
    [nodes, previewNodes],
  );
  const displayNode = useCallback(
    (id: string) => previewNodes.get(id) ?? nodeById.get(id),
    [nodeById, previewNodes],
  );
  return { nodeById, previewNodes, visibleNodes, displayNode };
}
