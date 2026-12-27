// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type {
  AiMessage,
  Failure,
  KbSourceEvent,
  KbTraceEvent,
  McpToolTraceEvent,
} from '../../api/api';
import { shouldEscalate } from '../../components/failurePolicy';

export const DEFAULT_MODEL = '__default';
/** The model's context window: only this many most recent messages travel with each request. */
export const CONTEXT_WINDOW = 40;
export type MessageStatus = 'streaming' | 'done' | 'stopped' | 'error';
export type ChatMessage = AiMessage & {
  id: number;
  status: MessageStatus;
  modelLabel?: string | undefined;
  structured?: boolean | undefined;
  mcpTools?: McpToolTraceEvent[] | undefined;
  kbSources?: KbSourceEvent[] | undefined;
  kbTrace?: KbTraceEvent[] | undefined;
};

export function shouldEscalateChat(failure: Failure): boolean {
  return shouldEscalate(failure);
}

export function mergeToolEvent(
  current: McpToolTraceEvent[] | undefined,
  incoming: McpToolTraceEvent,
): McpToolTraceEvent[] {
  const tools = current ? [...current] : [];
  const index = tools.findIndex((tool) => tool.callId === incoming.callId);
  if (index < 0) return [...tools, incoming];
  tools[index] = { ...tools[index], ...incoming };
  return tools;
}

export function newFailure(key: 'ai.stream.interrupted' | 'ai.stream.empty'): Failure {
  return { kind: 'unknown', code: null, message: { key } };
}
