// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import {
  isFailure,
  listAiModels,
  listKbDatasets,
  listSelectableMcpServers,
  streamAiChat,
  type AiConfigView,
  type AiMessage,
  type AiModelView,
  type KbDatasetView,
  type KbTraceEvent,
  type Failure,
  type McpSelectableServer,
  type McpToolTraceEvent,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { usePermissions } from '../../permissions/PermissionProvider';
import {
  CONTEXT_WINDOW,
  DEFAULT_MODEL,
  mergeToolEvent,
  newFailure,
  type ChatMessage,
} from './aiChatModel';

/** The chat's reads, stream lifecycle, selection and draft state; the view composes toolbar, log and composer. */
export function useAiChat(config: AiConfigView | null) {
  const permissions = usePermissions();
  const canUseMcp = permissions.can('USE_EXTERNAL_MCP');
  const canUseKb = permissions.can('USE_KB_SEARCH') || permissions.can('MANAGE_KB');
  const [mcpServers, setMcpServers] = useState<McpSelectableServer[]>([]);
  const [selectedMcp, setSelectedMcp] = useState<string>();
  const [datasets, setDatasets] = useState<KbDatasetView[]>([]);
  const [selectedDatasets, setSelectedDatasets] = useState<string[]>([]);
  const [kbSearch, setKbSearch] = useState(false);
  const onReadFailure = useReport('ai-chat-models');
  const onStreamFailure = useReport('ai-chat-stream');
  const [models, setModels] = useState<AiModelView[]>([]);
  const [modelsLoading, setModelsLoading] = useState(true);
  const [modelsFailure, setModelsFailure] = useState<Failure | null>(null);
  const [selectedModel, setSelectedModel] = useState<string>();
  const [structured, setStructured] = useState(false);
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [draft, setDraft] = useState('');
  const [streaming, setStreaming] = useState(false);
  const [chatFailure, setChatFailure] = useState<Failure | null>(null);
  const [copiedId, setCopiedId] = useState<number | null>(null);
  const controllerRef = useRef<AbortController | null>(null);
  const nextIdRef = useRef(1);
  const logRef = useRef<HTMLDivElement>(null);
  const copiedTimerRef = useRef<number | null>(null);

  // "Deployment defaults" no longer exist as a source: the fallback entry only names legacy
  // tenant variables; anything else has no chat-available config to fall back to.
  const fallback = config?.chatAvailable === true && config?.source === 'LEGACY';
  // Once a conversation outgrows the context window the oldest turns silently stop being sent
  // (HIG: state known limits up front). Count by the same rule `send` uses, so the notice appears
  // exactly one turn before the first message would be dropped.
  const historyCount = messages.reduce(
    (count, message) => count + (message.content.trim().length > 0 ? 1 : 0),
    0,
  );
  const contextTruncated = historyCount + 1 > CONTEXT_WINDOW;
  const providerConfigured = config?.source === 'PROVIDER' && config.chatAvailable === true;
  const usableModels = useMemo(
    () => models.filter((model) => model.usable && model.enabled && model.providerEnabled),
    [models],
  );
  const selectionReady = fallback
    ? selectedModel === DEFAULT_MODEL
    : selectedModel !== undefined && usableModels.some((model) => model.id === selectedModel);

  const loadModels = useCallback(async () => {
    setModelsLoading(true);
    const answer = await listAiModels(undefined, 'CHAT');
    if (isFailure(answer)) {
      setModelsFailure(answer);
      onReadFailure(escalatedFailure([answer]));
    } else {
      setModels(answer);
      setModelsFailure(null);
      onReadFailure(null);
    }
    setModelsLoading(false);
  }, [onReadFailure]); // stable wrapper; the shell's reporter identity is not a data dependency

  useEffect(() => {
    void loadModels();
  }, [loadModels]);

  useEffect(() => {
    if (!canUseKb) return;
    let active = true;
    void listKbDatasets('ACTIVE').then((answer) => {
      if (!active || isFailure(answer)) return;
      setDatasets(answer);
      setSelectedDatasets((current) =>
        current.filter((id) => answer.some((item) => item.id === id)),
      );
    });
    return () => {
      active = false;
    };
  }, [canUseKb]);

  useEffect(() => {
    if (!canUseMcp) return;
    let active = true;
    void listSelectableMcpServers().then((answer) => {
      if (!active || isFailure(answer)) return;
      setMcpServers(answer);
      setSelectedMcp((current) =>
        current && answer.some((server) => server.id === current) ? current : undefined,
      );
    });
    return () => {
      active = false;
    };
  }, [canUseMcp]);

  useEffect(() => {
    if (selectedModel === undefined) {
      if (fallback) {
        setSelectedModel(DEFAULT_MODEL);
        return;
      }
      const preferred =
        usableModels.find((model) => model.id === config?.modelId) ??
        usableModels.find((model) => model.isDefault) ??
        usableModels[0];
      if (preferred !== undefined) {
        setSelectedModel(preferred.id);
      }
      return;
    }
    if (usableModels.length > 0 && !usableModels.some((model) => model.id === selectedModel)) {
      const preferred =
        usableModels.find((model) => model.id === config?.modelId) ??
        usableModels.find((model) => model.isDefault) ??
        usableModels[0];
      setSelectedModel(preferred?.id);
    }
  }, [fallback, config?.modelId, selectedModel, usableModels]);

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

  const groups = useMemo(() => {
    const byProvider = new Map<string, AiModelView[]>();
    for (const model of usableModels) {
      const group = byProvider.get(model.providerName) ?? [];
      group.push(model);
      byProvider.set(model.providerName, group);
    }
    return [...byProvider.entries()].map(([provider, options]) => ({
      label: provider,
      options: options.map((model) => ({
        value: model.id,
        label: `${model.displayName}${model.isDefault ? ` · ${t('ai.models.default')}` : ''}`,
      })),
    }));
  }, [usableModels]);

  const modelOptions = [
    ...(fallback
      ? [
          {
            value: DEFAULT_MODEL,
            label: t('ai.chat.defaultWithSource', {
              source: t('ai.source.LEGACY'),
            }),
          },
        ]
      : []),
    ...groups,
  ];

  const currentModelLabel =
    selectedModel === DEFAULT_MODEL
      ? t('ai.chat.defaultWithSource', { source: t('ai.source.LEGACY') })
      : usableModels.find((model) => model.id === selectedModel)?.displayName;

  const explicitNoModel =
    !fallback &&
    !providerConfigured &&
    !modelsLoading &&
    usableModels.length === 0 &&
    config !== null;

  const updateAssistant = useCallback((id: number, patch: Partial<ChatMessage>) => {
    setMessages((current) =>
      current.map((message) => (message.id === id ? { ...message, ...patch } : message)),
    );
  }, []);

  const updateTool = useCallback((id: number, tool: McpToolTraceEvent) => {
    setMessages((current) =>
      current.map((message) =>
        message.id === id
          ? { ...message, mcpTools: mergeToolEvent(message.mcpTools, tool) }
          : message,
      ),
    );
  }, []);

  const updateKbTrace = useCallback((id: number, trace: KbTraceEvent) => {
    setMessages((current) =>
      current.map((message) =>
        message.id === id
          ? { ...message, kbTrace: [...(message.kbTrace ?? []), trace].slice(-20) }
          : message,
      ),
    );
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
    fallback,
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

  const onComposerKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      void send();
    }
  };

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

  const retryFailures = () => {
    setChatFailure(null);
    if (modelsFailure !== null) {
      void loadModels();
    }
  };

  return {
    canUseMcp,
    canUseKb,
    mcpServers,
    selectedMcp,
    selectMcp: (value?: string) => {
      setSelectedMcp(value);
      if (value) setStructured(false);
    },
    datasets,
    selectedDatasets,
    selectDatasets: (value: string[]) => {
      setSelectedDatasets(value);
      if (value.length > 0) setKbSearch(true);
    },
    kbSearch,
    setKbSearch,
    structured,
    setStructured,
    modelsLoading,
    modelsFailure,
    selectedModel,
    setSelectedModel,
    modelOptions,
    messages,
    draft,
    setDraft,
    streaming,
    chatFailure,
    setChatFailure,
    copiedId,
    copy,
    explicitNoModel,
    selectionReady,
    contextTruncated,
    logRef,
    send,
    stop,
    newChat,
    onComposerKeyDown,
    retryFailures,
  };
}

export type AiChatModel = ReturnType<typeof useAiChat>;
