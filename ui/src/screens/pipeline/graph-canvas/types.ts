// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { GraphPoint } from '../graphModel';

export type CanvasNode = GraphPoint & {
  id: string;
  title: string;
  subtitle?: string;
  status?: string;
  parentId?: string | null;
  badges?: string[];
  blocked?: boolean;
  tooltip?: string;
};

export type CanvasEdge = {
  id: string;
  from: string;
  to: string;
  label?: string;
  state?: string;
};

/** The virtual coordinate window the pan/zoom geometry starts from. */
export const CANVAS_WIDTH = 960;
export const CANVAS_HEIGHT = 520;
