import {
  CheckOutlined,
  CopyOutlined,
  PlusOutlined,
  SendOutlined,
  StopOutlined,
} from '@ant-design/icons';
import { Button, Card, Empty, Flex, Input, Select, Space, Switch, Tooltip, Typography } from 'antd';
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
  type KbSourceEvent,
  type KbTraceEvent,
  type McpSelectableServer,
  type McpToolTraceEvent,
  type Failure,
} from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { FailureAlert, type Reporter } from '../../components/FailureAlert';
import { escalatedFailure, shouldEscalate } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { TruncationNotice } from '../../components/TruncationNotice';
import { MarkdownContent } from './MarkdownContent';
import { McpToolTrace } from './McpToolTrace';
import { usePermissions } from '../../permissions/PermissionProvider';

const DEFAULT_MODEL = '__default';
/** The model's context window: only this many most recent messages travel with each request. */
const CONTEXT_WINDOW = 40;
type MessageStatus = 'streaming' | 'done' | 'stopped' | 'error';
type ChatMessage = AiMessage & {
  id: number;
  status: MessageStatus;
  modelLabel?: string;
  structured?: boolean;
  mcpTools?: McpToolTraceEvent[];
  kbSources?: KbSourceEvent[];
  kbTrace?: KbTraceEvent[];
};

function shouldEscalateChat(failure: Failure): boolean {
  return shouldEscalate(failure);
}

function mergeToolEvent(
  current: McpToolTraceEvent[] | undefined,
  incoming: McpToolTraceEvent,
): McpToolTraceEvent[] {
  const tools = current ? [...current] : [];
  const index = tools.findIndex((tool) => tool.callId === incoming.callId);
  if (index < 0) return [...tools, incoming];
  tools[index] = { ...tools[index], ...incoming };
  return tools;
}

function newFailure(key: 'ai.stream.interrupted' | 'ai.stream.empty'): Failure {
  return { kind: 'unknown', code: null, message: { key } };
}

function StructuredAnswer(props: { content: string }) {
  const parsed = useMemo(() => {
    try {
      return { value: JSON.parse(props.content) as unknown };
    } catch {
      return null;
    }
  }, [props.content]);
  if (parsed === null) {
    return (
      <>
        <Typography.Text type="secondary" className="lp-ai-json-note">
          {t('ai.chat.invalidJson')}
        </Typography.Text>
        <pre className="lp-ai-code">
          <code>{props.content}</code>
        </pre>
      </>
    );
  }
  return (
    <pre className="lp-ai-code">
      <code>{JSON.stringify(parsed.value, null, 2)}</code>
    </pre>
  );
}

export function AiChat(props: {
  config: AiConfigView | null;
  canConfigureModels: boolean;
  onOpenModels: () => void;
  report: Reporter;
}) {
  const permissions = usePermissions();
  const canUseMcp = permissions.can('USE_EXTERNAL_MCP');
  const canUseKb = permissions.can('USE_KB_SEARCH') || permissions.can('MANAGE_KB');
  const [mcpServers, setMcpServers] = useState<McpSelectableServer[]>([]);
  const [selectedMcp, setSelectedMcp] = useState<string>();
  const [datasets, setDatasets] = useState<KbDatasetView[]>([]);
  const [selectedDatasets, setSelectedDatasets] = useState<string[]>([]);
  const [kbSearch, setKbSearch] = useState(false);
  const reportRef = useRef(props.report);
  reportRef.current = props.report;
  const onReadFailure = useCallback(
    (failure: Parameters<ReturnType<Reporter>>[0]) => reportRef.current('ai-chat-models')(failure),
    [],
  );
  const onStreamFailure = props.report('ai-chat-stream');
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
  const fallback = props.config?.chatAvailable === true && props.config?.source === 'LEGACY';
  // Once a conversation outgrows the context window the oldest turns silently stop being sent
  // (HIG: state known limits up front). Count by the same rule `send` uses, so the notice appears
  // exactly one turn before the first message would be dropped.
  const historyCount = messages.reduce(
    (count, message) => count + (message.content.trim().length > 0 ? 1 : 0),
    0,
  );
  const contextTruncated = historyCount + 1 > CONTEXT_WINDOW;
  const providerConfigured =
    props.config?.source === 'PROVIDER' && props.config.chatAvailable === true;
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
        usableModels.find((model) => model.id === props.config?.modelId) ??
        usableModels.find((model) => model.isDefault) ??
        usableModels[0];
      if (preferred !== undefined) {
        setSelectedModel(preferred.id);
      }
      return;
    }
    if (usableModels.length > 0 && !usableModels.some((model) => model.id === selectedModel)) {
      const preferred =
        usableModels.find((model) => model.id === props.config?.modelId) ??
        usableModels.find((model) => model.isDefault) ??
        usableModels[0];
      setSelectedModel(preferred?.id);
    }
  }, [fallback, props.config?.modelId, selectedModel, usableModels]);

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

  const currentModelLabel =
    selectedModel === DEFAULT_MODEL
      ? t('ai.chat.defaultWithSource', { source: t('ai.source.LEGACY') })
      : usableModels.find((model) => model.id === selectedModel)?.displayName;

  const explicitNoModel =
    !fallback &&
    !providerConfigured &&
    !modelsLoading &&
    usableModels.length === 0 &&
    props.config !== null;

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

  return (
    <Card className="lp-ai-chat">
      <Flex vertical gap={12}>
        <div className="lp-ai-toolbar">
          <div className="lp-ai-toolbar-group">
            {canUseMcp && mcpServers.length > 0 ? (
              <Select
                allowClear
                className="lp-ai-mcp-select"
                aria-label={t('ai.mcp.server')}
                value={selectedMcp}
                onChange={(value) => {
                  setSelectedMcp(value);
                  if (value) setStructured(false);
                }}
                disabled={streaming}
                placeholder={t('ai.mcp.none')}
                options={mcpServers.map((server) => ({
                  value: server.id,
                  label: `${server.name} (${server.approvedToolCount})`,
                }))}
              />
            ) : null}
            {selectedMcp ? (
              <Typography.Text type="secondary" className="lp-ai-mcp-boundary">
                {t('ai.mcp.dataBoundary')}
              </Typography.Text>
            ) : null}
            {canUseKb && datasets.length > 0 ? (
              <Select
                mode="multiple"
                allowClear
                className="lp-ai-kb-select"
                aria-label={t('ai.chat.datasets')}
                value={selectedDatasets}
                onChange={(value) => {
                  setSelectedDatasets(value);
                  if (value.length > 0) setKbSearch(true);
                }}
                disabled={streaming}
                placeholder={t('ai.chat.datasets')}
                options={datasets.map((dataset) => ({ value: dataset.id, label: dataset.name }))}
              />
            ) : null}
            <Select
              className="lp-ai-model-select"
              aria-label={t('ai.chat.model')}
              value={selectedModel}
              loading={modelsLoading}
              onChange={setSelectedModel}
              placeholder={t('ai.chat.model')}
              options={[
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
              ]}
            />
          </div>
          <div className="lp-ai-toolbar-group">
            {canUseKb ? (
              <Tooltip title={t('ai.chat.kbSearchHint')}>
                <Space size={6}>
                  <Switch
                    aria-label={t('ai.chat.kbSearch')}
                    checked={kbSearch}
                    onChange={setKbSearch}
                    disabled={streaming}
                  />
                  <Typography.Text>{t('ai.chat.kbSearch')}</Typography.Text>
                </Space>
              </Tooltip>
            ) : null}
            <Tooltip title={t('ai.chat.structuredHint')}>
              <Space size={6}>
                <Switch
                  aria-label={t('ai.chat.structured')}
                  checked={structured}
                  onChange={setStructured}
                  disabled={streaming || Boolean(selectedMcp) || kbSearch}
                />
                <Typography.Text>{t('ai.chat.structured')}</Typography.Text>
              </Space>
            </Tooltip>
            <Button icon={<PlusOutlined />} onClick={newChat} disabled={messages.length === 0}>
              {t('ai.chat.new')}
            </Button>
          </div>
        </div>

        <InlineFailures failures={[modelsFailure, chatFailure]} onRetry={retryFailures} />
        {modelsFailure !== null ? (
          <Typography.Text type="secondary">{t('ai.chat.readFailure')}</Typography.Text>
        ) : null}
        <TruncationNotice truncated={contextTruncated} message={t('ai.chat.contextWindow')} />

        {/* role="log" already implies a polite announcement, so an explicit aria-live here would
            re-read the whole transcript on every streaming delta; aria-busy tells the reader to
            hold until the answer settles. */}
        <div
          ref={logRef}
          className="lp-ai-messages"
          role="log"
          aria-busy={streaming}
          aria-label={t('ai.chat.messages')}
        >
          {messages.length === 0 ? (
            explicitNoModel ? (
              <Empty
                description={
                  <Flex vertical gap={8} align="center">
                    <Typography.Text strong>{t('ai.chat.noModelTitle')}</Typography.Text>
                    <Typography.Text type="secondary">
                      {props.canConfigureModels
                        ? t('ai.chat.noModelOwner')
                        : t('ai.chat.noModelMember')}
                    </Typography.Text>
                    {props.canConfigureModels ? (
                      <Button type="primary" onClick={props.onOpenModels}>
                        {t('ai.chat.goModels')}
                      </Button>
                    ) : null}
                  </Flex>
                }
              />
            ) : (
              <Empty
                description={
                  <Flex vertical gap={4}>
                    <Typography.Text strong>{t('ai.chat.emptyTitle')}</Typography.Text>
                    <Typography.Text type="secondary">{t('ai.chat.emptyBody')}</Typography.Text>
                  </Flex>
                }
              />
            )
          ) : (
            messages.map((message) => (
              <article
                key={message.id}
                className={`lp-ai-message lp-ai-message--${message.role}`}
                aria-label={message.role === 'user' ? t('ai.chat.you') : t('ai.chat.assistant')}
              >
                <div className="lp-ai-message-meta">
                  <Typography.Text strong>
                    {message.role === 'user' ? t('ai.chat.you') : t('ai.chat.assistant')}
                  </Typography.Text>
                  {message.modelLabel ? (
                    <Typography.Text type="secondary">{message.modelLabel}</Typography.Text>
                  ) : null}
                  {message.status === 'stopped' ? (
                    <Typography.Text type="warning">{t('ai.chat.stopped')}</Typography.Text>
                  ) : null}
                  {message.role === 'assistant' && message.content.length > 0 ? (
                    <Button
                      type="text"
                      size="small"
                      aria-label={t('ai.chat.copy')}
                      icon={copiedId === message.id ? <CheckOutlined /> : <CopyOutlined />}
                      onClick={() => void copy(message)}
                    >
                      {copiedId === message.id ? t('ai.chat.copied') : t('ai.chat.copy')}
                    </Button>
                  ) : null}
                </div>
                <div className="lp-ai-message-body">
                  {message.role === 'assistant' ? (
                    <McpToolTrace tools={message.mcpTools ?? []} />
                  ) : null}
                  {message.role === 'assistant' &&
                  message.kbSources &&
                  message.kbSources.length > 0 ? (
                    <Space direction="vertical" size={2} className="lp-ai-kb-sources">
                      <Typography.Text type="secondary">{t('ai.chat.sources')}</Typography.Text>
                      {message.kbSources.map((source) => (
                        <Typography.Text
                          key={`${source.documentId}-${source.ordinal}`}
                          type="secondary"
                        >
                          {`${source.documentTitle ?? source.documentId} · ${source.heading ?? ''} · ${source.score.toFixed(2)}`}
                        </Typography.Text>
                      ))}
                    </Space>
                  ) : null}
                  {message.content.length === 0 && message.status === 'streaming' ? (
                    <Typography.Text type="secondary">{t('ai.chat.sending')}…</Typography.Text>
                  ) : message.role === 'assistant' &&
                    message.structured &&
                    message.status === 'done' ? (
                    <StructuredAnswer content={message.content} />
                  ) : (
                    <MarkdownContent content={message.content} />
                  )}
                </div>
              </article>
            ))
          )}
        </div>

        {explicitNoModel ? null : (
          <div className="lp-ai-composer">
            <Input.TextArea
              aria-label={t('ai.chat.composer')}
              value={draft}
              onChange={(event) => setDraft(event.target.value)}
              onKeyDown={onComposerKeyDown}
              placeholder={t('ai.chat.placeholder')}
              autoSize={{ minRows: 2, maxRows: 8 }}
              maxLength={8000}
              disabled={streaming}
            />
            <div className="lp-ai-composer-actions">
              <Typography.Text type="secondary">{t('ai.chat.emptyBody')}</Typography.Text>
              {streaming ? (
                <Button danger icon={<StopOutlined />} onClick={stop}>
                  {t('ai.chat.stop')}
                </Button>
              ) : (
                <Button
                  type="primary"
                  icon={<SendOutlined />}
                  onClick={() => void send()}
                  disabled={draft.trim() === '' || !selectionReady}
                >
                  {t('ai.chat.send')}
                </Button>
              )}
            </div>
          </div>
        )}
        {chatFailure !== null && !shouldEscalateChat(chatFailure) ? (
          <FailureAlert
            failure={chatFailure}
            onClose={() => setChatFailure(null)}
            marginBottom={0}
          />
        ) : null}
      </Flex>
    </Card>
  );
}
