// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { CheckOutlined, CopyOutlined } from '@ant-design/icons';
import { Button, Space, Typography } from 'antd';
import { useMemo } from 'react';
import { t } from '../../i18n/i18n';
import { MarkdownContent } from './MarkdownContent';
import { McpToolTrace } from './McpToolTrace';
import type { ChatMessage } from './aiChatModel';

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

export function AiChatMessage(props: {
  message: ChatMessage;
  copied: boolean;
  onCopy: (message: ChatMessage) => void;
}) {
  const message = props.message;
  return (
    <article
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
            icon={props.copied ? <CheckOutlined /> : <CopyOutlined />}
            onClick={() => props.onCopy(message)}
          >
            {props.copied ? t('ai.chat.copied') : t('ai.chat.copy')}
          </Button>
        ) : null}
      </div>
      <div className="lp-ai-message-body">
        {message.role === 'assistant' ? <McpToolTrace tools={message.mcpTools ?? []} /> : null}
        {message.role === 'assistant' && message.kbSources && message.kbSources.length > 0 ? (
          <Space orientation="vertical" size={2} className="lp-ai-kb-sources">
            <Typography.Text type="secondary">{t('ai.chat.sources')}</Typography.Text>
            {message.kbSources.map((source) => (
              <Typography.Text key={`${source.documentId}-${source.ordinal}`} type="secondary">
                {`${source.documentTitle ?? source.documentId} · ${source.heading ?? ''} · ${source.score.toFixed(2)}`}
              </Typography.Text>
            ))}
          </Space>
        ) : null}
        {message.content.length === 0 && message.status === 'streaming' ? (
          <Typography.Text type="secondary">{t('ai.chat.sending')}…</Typography.Text>
        ) : message.role === 'assistant' && message.structured && message.status === 'done' ? (
          <StructuredAnswer content={message.content} />
        ) : (
          <MarkdownContent content={message.content} />
        )}
      </div>
    </article>
  );
}
