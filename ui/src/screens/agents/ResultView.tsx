import { Card, Descriptions, Space, Tag, Typography } from 'antd';
import type { CommandRun } from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { t } from '../../i18n/i18n';

export function ResultView(props: { result: CommandRun }) {
  const { result } = props;
  return (
    <Card size="small" title={t('result.title')} style={{ marginTop: 'var(--lp-space-2)' }}>
      <Descriptions column={1} size="small">
        <Descriptions.Item label={t('common.commandId')}>
          <IdentifierText id={result.commandId} copyable />
        </Descriptions.Item>
        <Descriptions.Item label={t('result.status')}>
          <Tag color={result.status === 'FAILED' ? 'red' : undefined}>{result.status}</Tag>
          {result.failureReason !== null ? ` (${result.failureReason})` : null}
        </Descriptions.Item>
        <Descriptions.Item label={t('result.exitCode')}>
          {result.exitCode === null ? <Tag>{t('result.exitNull')}</Tag> : result.exitCode}
        </Descriptions.Item>
        <Descriptions.Item label={t('result.stdout')}>
          <Space size={6}>
            {result.stdoutBytes} B{' '}
            <Typography.Text code>{result.stdoutSha256?.slice(0, 16) ?? '—'}…</Typography.Text>
          </Space>
        </Descriptions.Item>
        <Descriptions.Item label={t('result.stderr')}>
          <Space size={6}>
            {result.stderrBytes} B{' '}
            <Typography.Text code>{result.stderrSha256?.slice(0, 16) ?? '—'}…</Typography.Text>
          </Space>
        </Descriptions.Item>
        <Descriptions.Item label={t('result.flags')}>
          <Space size={4} wrap>
            {result.truncated ? <Tag color="orange">{t('result.truncated')}</Tag> : null}
            {result.status === 'TIMED_OUT' ? <Tag color="red">{t('result.timedOut')}</Tag> : null}
            {result.environmentDropped ? (
              <Tag color="gold">{t('result.environmentDropped')}</Tag>
            ) : null}
            {result.refusalCode ? (
              <Tag color="volcano">{t('result.refused', { code: result.refusalCode })}</Tag>
            ) : null}
            {!result.truncated && result.status !== 'TIMED_OUT' ? (
              <Tag>{t('result.complete')}</Tag>
            ) : null}
          </Space>
        </Descriptions.Item>
      </Descriptions>
      <Typography.Paragraph
        type="secondary"
        style={{ marginTop: 'var(--lp-space-2)', marginBottom: 'var(--lp-space-0)' }}
      >
        {t('result.explainer')}
      </Typography.Paragraph>
    </Card>
  );
}
