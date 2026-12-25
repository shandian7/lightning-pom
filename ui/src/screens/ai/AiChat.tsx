// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { SendOutlined, StopOutlined } from '@ant-design/icons';
import { Button, Card, Empty, Flex, Input, Typography } from 'antd';
import type { AiConfigView } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { FailureAlert } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';
import { TruncationNotice } from '../../components/TruncationNotice';
import { AiChatMessage } from './AiChatMessage';
import { AiChatToolbar } from './AiChatToolbar';
import { shouldEscalateChat } from './aiChatModel';
import { useAiChat } from './useAiChat';

export function AiChat(props: {
  config: AiConfigView | null;
  canConfigureModels: boolean;
  onOpenModels: () => void;
}) {
  const chat = useAiChat(props.config);

  return (
    <Card className="lp-ai-chat">
      <Flex vertical gap={12}>
        <AiChatToolbar chat={chat} />

        <InlineFailures
          failures={[chat.modelsFailure, chat.chatFailure]}
          onRetry={chat.retryFailures}
        />
        {chat.modelsFailure !== null ? (
          <Typography.Text type="secondary">{t('ai.chat.readFailure')}</Typography.Text>
        ) : null}
        <TruncationNotice truncated={chat.contextTruncated} message={t('ai.chat.contextWindow')} />

        {/* role="log" already implies a polite announcement, so an explicit aria-live here would
            re-read the whole transcript on every streaming delta; aria-busy tells the reader to
            hold until the answer settles. */}
        <div
          ref={chat.logRef}
          className="lp-ai-messages"
          role="log"
          aria-busy={chat.streaming}
          aria-label={t('ai.chat.messages')}
        >
          {chat.messages.length === 0 ? (
            chat.explicitNoModel ? (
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
            chat.messages.map((message) => (
              <AiChatMessage
                key={message.id}
                message={message}
                copied={chat.copiedId === message.id}
                onCopy={(target) => void chat.copy(target)}
              />
            ))
          )}
        </div>

        {chat.explicitNoModel ? null : (
          <div className="lp-ai-composer">
            <Input.TextArea
              aria-label={t('ai.chat.composer')}
              value={chat.draft}
              onChange={(event) => chat.setDraft(event.target.value)}
              onKeyDown={chat.onComposerKeyDown}
              placeholder={t('ai.chat.placeholder')}
              autoSize={{ minRows: 2, maxRows: 8 }}
              maxLength={8000}
              disabled={chat.streaming}
            />
            <div className="lp-ai-composer-actions">
              <Typography.Text type="secondary">{t('ai.chat.emptyBody')}</Typography.Text>
              {chat.streaming ? (
                <Button danger icon={<StopOutlined />} onClick={chat.stop}>
                  {t('ai.chat.stop')}
                </Button>
              ) : (
                <Button
                  type="primary"
                  icon={<SendOutlined />}
                  onClick={() => void chat.send()}
                  disabled={chat.draft.trim() === '' || !chat.selectionReady}
                >
                  {t('ai.chat.send')}
                </Button>
              )}
            </div>
          </div>
        )}
        {chat.chatFailure !== null && !shouldEscalateChat(chat.chatFailure) ? (
          <FailureAlert
            failure={chat.chatFailure}
            onClose={() => chat.setChatFailure(null)}
            marginBottom={0}
          />
        ) : null}
      </Flex>
    </Card>
  );
}
