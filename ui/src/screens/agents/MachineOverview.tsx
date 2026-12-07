import { Card, Descriptions, Space, Tag, Typography } from 'antd';
import type { Agent } from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { when } from '../../utils/time';
import { t } from '../../i18n/i18n';

/** The facts a machine detail page opens on: who it is, what it runs, and when it last reported. */
export function MachineOverview(props: { agent: Agent }) {
  const { agent } = props;
  return (
    <Card title={t('agents.overview')}>
      <Descriptions column={{ xs: 1, sm: 2 }} size="small">
        <Descriptions.Item label={t('common.name')}>{agent.name}</Descriptions.Item>
        <Descriptions.Item label={t('common.status')}>
          {agent.revokedAtEpochMillis !== null ? (
            <Tag color="red">{t('common.revokedAt', { at: when(agent.revokedAtEpochMillis) })}</Tag>
          ) : (
            <Tag color="green">{t('common.active')}</Tag>
          )}
        </Descriptions.Item>
        <Descriptions.Item label={t('common.version')}>
          <Space size={4}>
            {agent.agentVersion ?? '—'}
            {agent.versionMatches === false ? (
              <Tag color="red">{t('agents.versionMismatch')}</Tag>
            ) : null}
          </Space>
        </Descriptions.Item>
        <Descriptions.Item label={t('common.lastHeartbeat')}>
          {when(agent.lastSeenAtEpochMillis)}
        </Descriptions.Item>
        <Descriptions.Item label={t('agents.overview.session')}>
          {agent.lastSeenAtEpochMillis === null
            ? t('agents.overview.neverSeen')
            : t('agents.overview.lastSeen', { at: when(agent.lastSeenAtEpochMillis) })}
        </Descriptions.Item>
        <Descriptions.Item label={t('common.enrolledAt')}>
          {when(agent.enrolledAtEpochMillis)}
        </Descriptions.Item>
        <Descriptions.Item label={t('common.id')}>
          <IdentifierText id={agent.id} copyable />
        </Descriptions.Item>
        <Descriptions.Item label={t('agents.publicKeyFingerprint')}>
          <Typography.Text code copyable={{ text: agent.publicKeyFingerprint }}>
            {agent.publicKeyFingerprint}
          </Typography.Text>
        </Descriptions.Item>
      </Descriptions>
    </Card>
  );
}
