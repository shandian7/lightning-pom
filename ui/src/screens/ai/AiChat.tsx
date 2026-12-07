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
  streamAiChat,
  type AiConfigView,
  type AiMessage,
  type AiModelView,
  type Failure,
} from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { FailureAlert, type Reporter } from '../../components/FailureAlert';
import { escalatedFailure, shouldEscalate } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';

const DEFAULT_MODEL = '__default';
type MessageStatus = 'streaming' | 'done' | 'stopped' | 'error';
type ChatMessage = AiMessage & {
  id: number;
  status: MessageStatus;
  modelLabel?: string;
  structured?: boolean;
};

function shouldEscalateChat(failure: Failure): boolean {
  return shouldEscalate(failure);
}

function newFailure(key: 'ai.stream.interrupted' | 'ai.stream.empty'): Failure {
  return { kind: 'unknown', code: null, message: { key } };
}

function plainTextWithCodeBlocks(content: string) {
  const parts = content.split(/```(?:[^\n`]*)\n?([\s\S]*?)```/g);
  return parts.map((part, index) => {
    const key = `${index}-${part.slice(0, 24)}`;
    return index % 2 === 1 ? (
      <pre key={key} className="lp-ai-code">
        <code>{part.replace(/\n$/, '')}</code>
      </pre>
    ) : (
      <span key={key} className="lp-ai-text">
        {part}
      </span>
    );
  });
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

  const fallback =
    props.config?.chatAvailable === true &&
    (props.config?.source === 'LEGACY' || props.config?.source === 'DEPLOYMENT');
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
      ? t('ai.chat.defaultWithSource', {
          source: t(
            props.config?.source === 'LEGACY' ? 'ai.source.LEGACY' : 'ai.source.DEPLOYMENT',
          ),
        })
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
    const requestMessages = [...history, { role: 'user' as const, content: prompt }].slice(-40);
    const userId = nextIdRef.current++;
    const assistantId = nextIdRef.current++;
    const modelLabel = currentModelLabel;
    const assistantStructured = structured;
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
      },
      {
        signal: controller.signal,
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
    streaming,
    structured,
    updateAssistant,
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
    <Card
      className="lp-ai-chat"
      title={
        <Space wrap>
          <span>{t('ai.tabs.chat')}</span>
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
                        source: t(
                          props.config?.source === 'LEGACY'
                            ? 'ai.source.LEGACY'
                            : 'ai.source.DEPLOYMENT',
                        ),
                      }),
                    },
                  ]
                : []),
              ...groups,
            ]}
          />
        </Space>
      }
      extra={
        <Space wrap>
          <Tooltip title={t('ai.chat.structuredHint')}>
            <Space size={6}>
              <Switch
                aria-label={t('ai.chat.structured')}
                checked={structured}
                onChange={setStructured}
                disabled={streaming}
              />
              <Typography.Text>{t('ai.chat.structured')}</Typography.Text>
            </Space>
          </Tooltip>
          <Button icon={<PlusOutlined />} onClick={newChat} disabled={messages.length === 0}>
            {t('ai.chat.new')}
          </Button>
        </Space>
      }
    >
      <Flex vertical gap={12}>
        <InlineFailures failures={[modelsFailure, chatFailure]} onRetry={retryFailures} />
        {modelsFailure !== null ? (
          <Typography.Text type="secondary">{t('ai.chat.readFailure')}</Typography.Text>
        ) : null}

        <div
          ref={logRef}
          className="lp-ai-messages"
          role="log"
          aria-live="polite"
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
                  {message.content.length === 0 && message.status === 'streaming' ? (
                    <Typography.Text type="secondary">{t('ai.chat.sending')}…</Typography.Text>
                  ) : message.role === 'assistant' &&
                    message.structured &&
                    message.status === 'done' ? (
                    <StructuredAnswer content={message.content} />
                  ) : (
                    plainTextWithCodeBlocks(message.content)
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
