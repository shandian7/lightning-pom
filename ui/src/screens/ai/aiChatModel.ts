// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { KeyboardEvent } from 'react';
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

/** Applies a partial patch to one transcript row. */
export function patchAssistant(
  messages: ChatMessage[],
  id: number,
  patch: Partial<ChatMessage>,
): ChatMessage[] {
  return messages.map((message) => (message.id === id ? { ...message, ...patch } : message));
}

/** Merges one MCP tool trace event into its transcript row. */
export function patchToolEvent(
  messages: ChatMessage[],
  id: number,
  tool: McpToolTraceEvent,
): ChatMessage[] {
  return messages.map((message) =>
    message.id === id ? { ...message, mcpTools: mergeToolEvent(message.mcpTools, tool) } : message,
  );
}

/** Appends one KB trace event to its transcript row, keeping the most recent 20. */
export function patchKbTrace(
  messages: ChatMessage[],
  id: number,
  trace: KbTraceEvent,
): ChatMessage[] {
  return messages.map((message) =>
    message.id === id
      ? { ...message, kbTrace: [...(message.kbTrace ?? []), trace].slice(-20) }
      : message,
  );
}

/** Enter without Shift sends the draft; an IME composition Enter is left to the IME. */
export function enterToSend(event: KeyboardEvent<HTMLTextAreaElement>, send: () => void): void {
  if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
    event.preventDefault();
    send();
  }
}
