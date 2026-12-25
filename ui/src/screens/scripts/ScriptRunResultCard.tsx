// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Card, Descriptions, Space, Tag, Typography } from 'antd';
import type { CommandRun } from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { t, type MessageKey } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { COMMAND_RUN_STATUS_COLOR } from './constants';

export function ScriptRunResultCard(props: { result: CommandRun }) {
  const result = props.result;
  return (
    <Card
      size="small"
      title={t('result.title')}
      extra={
        <Tag color={COMMAND_RUN_STATUS_COLOR[result.status]}>
          {t(`scripts.status.${result.status}` as MessageKey)}
        </Tag>
      }
    >
      <Descriptions
        column={1}
        size="small"
        items={[
          {
            label: t('scripts.result.runId'),
            children: <IdentifierText id={result.runId} copyable />,
          },
          {
            label: t('common.commandId'),
            children: <IdentifierText id={result.commandId} copyable />,
          },
          {
            label: t('result.exitCode'),
            children: result.exitCode === null ? t('result.exitNull') : result.exitCode,
          },
          {
            label: t('result.flags'),
            children: (
              <Space size={4} wrap>
                {result.status === 'TIMED_OUT' ? (
                  <Tag color="warning">{t('result.timedOut')}</Tag>
                ) : null}
                {result.truncated ? <Tag color="warning">{t('result.truncated')}</Tag> : null}
                {result.outputIncomplete ? (
                  <Tag color="warning">{t('result.outputIncomplete')}</Tag>
                ) : null}
                {result.status !== 'TIMED_OUT' && !result.truncated && !result.outputIncomplete ? (
                  <Tag color="green">{t('result.complete')}</Tag>
                ) : null}
              </Space>
            ),
          },
          {
            label: t('result.stdout'),
            children: (
              <>
                <Typography.Text code copyable={{ text: result.stdoutSha256 ?? '' }}>
                  {result.stdoutSha256 ?? '—'}
                </Typography.Text>{' '}
                <Typography.Text type="secondary">
                  {t('common.bytes')} {result.stdoutBytes}
                </Typography.Text>
              </>
            ),
          },
          {
            label: t('result.stderr'),
            children: (
              <>
                <Typography.Text code copyable={{ text: result.stderrSha256 ?? '' }}>
                  {result.stderrSha256 ?? '—'}
                </Typography.Text>{' '}
                <Typography.Text type="secondary">
                  {t('common.bytes')} {result.stderrBytes}
                </Typography.Text>
              </>
            ),
          },
          {
            label: t('scripts.history.startedAt'),
            children: when(result.createdAtEpochMillis),
          },
        ]}
      />
      <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
        {t('result.explainer')}
      </Typography.Paragraph>
    </Card>
  );
}
