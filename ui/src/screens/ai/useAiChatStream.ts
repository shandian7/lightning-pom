// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState, type KeyboardEvent } from 'react';
import {
  streamAiChat,
  type AiMessage,
  type Failure,
  type KbTraceEvent,
  type McpToolTraceEvent,
} from '../../api/api';
import { escalatedFailure } from '../../components/failurePolicy';
import { useReport } from '../../components/FailureReporter';
import {
  CONTEXT_WINDOW,
  DEFAULT_MODEL,
  enterToSend,
  newFailure,
  patchAssistant,
  patchKbTrace,
  patchToolEvent,
  type ChatMessage,
} from './aiChatModel';

/** The chat transcript, the draft and the one in-flight stream that appends to it. */
export function useAiChatStream(options: {
  currentModelLabel: string | undefined;
  explicitNoModel: boolean;
  selectionReady: boolean;
  structured: boolean;
  selectedModel: string | undefined;
  selectedMcp: string | undefined;
  selectedDatasets: string[];
  kbSearch: boolean;
}) {
  const {
    currentModelLabel,
    explicitNoModel,
    selectionReady,
    structured,
    selectedModel,
    selectedMcp,
    selectedDatasets,
    kbSearch,
  } = options;
  const onStreamFailure = useReport('ai-chat-stream');
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [draft, setDraft] = useState('');
  const [streaming, setStreaming] = useState(false);
  const [chatFailure, setChatFailure] = useState<Failure | null>(null);
  const [copiedId, setCopiedId] = useState<number | null>(null);
  const controllerRef = useRef<AbortController | null>(null);
  const nextIdRef = useRef(1);
  const logRef = useRef<HTMLDivElement>(null);
  const copiedTimerRef = useRef<number | null>(null);

  // Once a conversation outgrows the context window the oldest turns silently stop being sent
  // (HIG: state known limits up front). Count by the same rule `send` uses, so the notice appears
  // exactly one turn before the first message would be dropped.
  const historyCount = messages.reduce(
    (count, message) => count + (message.content.trim().length > 0 ? 1 : 0),
    0,
  );
  const contextTruncated = historyCount + 1 > CONTEXT_WINDOW;

  useEffect(
    () => () => {
      controllerRef.current?.abort();
      if (copiedTimerRef.current !== null) {
        window.clearTimeout(copiedTimerRef.current);
      }
    },
    [],
  );

  useEffect(() => {
    const log = logRef.current;
    if (log !== null) {
      log.scrollTop = log.scrollHeight;
    }
  }, [messages]);

  const updateAssistant = useCallback((id: number, patch: Partial<ChatMessage>) => {
    setMessages((current) => patchAssistant(current, id, patch));
  }, []);

  const updateTool = useCallback((id: number, tool: McpToolTraceEvent) => {
    setMessages((current) => patchToolEvent(current, id, tool));
  }, []);

  const updateKbTrace = useCallback((id: number, trace: KbTraceEvent) => {
    setMessages((current) => patchKbTrace(current, id, trace));
  }, []);

  const stop = useCallback(() => {
    controllerRef.current?.abort();
  }, []);

  const newChat = useCallback(() => {
    controllerRef.current?.abort();
    setMessages([]);
    setChatFailure(null);
    setDraft('');
  }, []);

  const send = useCallback(async () => {
    const prompt = draft.trim();
    if (prompt === '' || streaming || explicitNoModel || !selectionReady) {
      return;
    }
    const history: AiMessage[] = messages
      .filter((message) => message.content.trim().length > 0)
      .map(({ role, content }) => ({ role, content }));
    const requestMessages = [...history, { role: 'user' as const, content: prompt }].slice(
      -CONTEXT_WINDOW,
    );
    const userId = nextIdRef.current++;
    const assistantId = nextIdRef.current++;
    const modelLabel = currentModelLabel;
    const assistantStructured = structured;
    const mcpServerId = selectedMcp;
    const requestedDatasets = [...selectedDatasets];
    const requestedKbSearch = kbSearch;
    setMessages((current) => [
      ...current,
      { id: userId, role: 'user', content: prompt, status: 'done' },
      {
        id: assistantId,
        role: 'assistant',
        content: '',
        status: 'streaming',
        modelLabel,
        structured: assistantStructured,
      },
    ]);
    setDraft('');
    setChatFailure(null);
    setStreaming(true);
    const controller = new AbortController();
    controllerRef.current = controller;
    let received = '';
    let completed = false;
    const failure = await streamAiChat(
      {
        messages: requestMessages,
        modelId:
          selectedModel === undefined || selectedModel === DEFAULT_MODEL ? null : selectedModel,
        structured: assistantStructured,
        mcpServerIds: mcpServerId ? [mcpServerId] : null,
        datasetIds: requestedDatasets.length > 0 ? requestedDatasets : null,
        kbSearch: requestedKbSearch,
      },
      {
        signal: controller.signal,
        onToolEvent: (_event, tool) => updateTool(assistantId, tool),
        onKbTrace: (trace) => updateKbTrace(assistantId, trace),
        onKbSources: (sources) => updateAssistant(assistantId, { kbSources: sources }),
        onDelta: (delta) => {
          received += delta;
          updateAssistant(assistantId, { content: received });
        },
        onDone: (data) => {
          completed = true;
          if (received.length === 0 && assistantStructured && data !== 'OK') {
            received = data;
            updateAssistant(assistantId, { content: data });
          }
        },
      },
    );
    controllerRef.current = null;
    setStreaming(false);
    if (controller.signal.aborted) {
      updateAssistant(assistantId, { status: 'stopped' });
      return;
    }
    if (failure !== null) {
      updateAssistant(assistantId, { status: 'error' });
      setChatFailure(failure);
      onStreamFailure(escalatedFailure([failure]));
      return;
    }
    if (!completed) {
      const interrupted = newFailure('ai.stream.interrupted');
      updateAssistant(assistantId, { status: 'error' });
      setChatFailure(interrupted);
      onStreamFailure(null);
      return;
    }
    onStreamFailure(null);
    updateAssistant(assistantId, { status: 'done' });
  }, [
    currentModelLabel,
    draft,
    explicitNoModel,
    messages,
    selectedModel,
    selectedMcp,
    selectedDatasets,
    kbSearch,
    streaming,
    structured,
    updateAssistant,
    updateKbTrace,
    updateTool,
    onStreamFailure,
    selectionReady,
  ]);

  const onComposerKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>) =>
    enterToSend(event, () => void send());

  const copy = async (message: ChatMessage) => {
    if (navigator.clipboard === undefined) {
      return;
    }
    try {
      await navigator.clipboard.writeText(message.content);
      setCopiedId(message.id);
      if (copiedTimerRef.current !== null) {
        window.clearTimeout(copiedTimerRef.current);
      }
      copiedTimerRef.current = window.setTimeout(() => setCopiedId(null), 1600);
    } catch {
      // The text remains selectable; copying is only a convenience.
    }
  };

  return {
    messages,
    draft,
    setDraft,
    streaming,
    chatFailure,
    setChatFailure,
    copiedId,
    copy,
    contextTruncated,
    logRef,
    send,
    stop,
    newChat,
    onComposerKeyDown,
  };
}
