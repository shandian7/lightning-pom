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
      <Descriptions column={1} size="small">
        <Descriptions.Item label={t('scripts.result.runId')}>
          <IdentifierText id={result.runId} copyable />
        </Descriptions.Item>
        <Descriptions.Item label={t('common.commandId')}>
          <IdentifierText id={result.commandId} copyable />
        </Descriptions.Item>
        <Descriptions.Item label={t('result.exitCode')}>
          {result.exitCode === null ? t('result.exitNull') : result.exitCode}
        </Descriptions.Item>
        <Descriptions.Item label={t('result.flags')}>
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
        </Descriptions.Item>
        <Descriptions.Item label={t('result.stdout')}>
          <Typography.Text code copyable={{ text: result.stdoutSha256 ?? '' }}>
            {result.stdoutSha256 ?? '—'}
          </Typography.Text>{' '}
          <Typography.Text type="secondary">
            {t('common.bytes')} {result.stdoutBytes}
          </Typography.Text>
        </Descriptions.Item>
        <Descriptions.Item label={t('result.stderr')}>
          <Typography.Text code copyable={{ text: result.stderrSha256 ?? '' }}>
            {result.stderrSha256 ?? '—'}
          </Typography.Text>{' '}
          <Typography.Text type="secondary">
            {t('common.bytes')} {result.stderrBytes}
          </Typography.Text>
        </Descriptions.Item>
        <Descriptions.Item label={t('scripts.history.startedAt')}>
          {when(result.createdAtEpochMillis)}
        </Descriptions.Item>
      </Descriptions>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
        {t('result.explainer')}
      </Typography.Paragraph>
    </Card>
  );
}
