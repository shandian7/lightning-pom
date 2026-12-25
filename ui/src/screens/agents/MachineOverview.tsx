// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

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
      <Descriptions
        column={{ xs: 1, sm: 2 }}
        size="small"
        items={[
          { label: t('common.name'), children: agent.name },
          {
            label: t('common.status'),
            children:
              agent.revokedAtEpochMillis !== null ? (
                <Tag color="red">
                  {t('common.revokedAt', { at: when(agent.revokedAtEpochMillis) })}
                </Tag>
              ) : (
                <Tag color="green">{t('common.active')}</Tag>
              ),
          },
          {
            label: t('common.version'),
            children: (
              <Space size={4}>
                {agent.agentVersion ?? '—'}
                {agent.versionMatches === false ? (
                  <Tag color="red">{t('agents.versionMismatch')}</Tag>
                ) : null}
              </Space>
            ),
          },
          { label: t('common.lastHeartbeat'), children: when(agent.lastSeenAtEpochMillis) },
          {
            label: t('agents.overview.session'),
            children:
              agent.lastSeenAtEpochMillis === null
                ? t('agents.overview.neverSeen')
                : t('agents.overview.lastSeen', { at: when(agent.lastSeenAtEpochMillis) }),
          },
          { label: t('common.enrolledAt'), children: when(agent.enrolledAtEpochMillis) },
          { label: t('common.id'), children: <IdentifierText id={agent.id} copyable /> },
          {
            label: t('agents.publicKeyFingerprint'),
            children: (
              <Typography.Text code copyable={{ text: agent.publicKeyFingerprint }}>
                {agent.publicKeyFingerprint}
              </Typography.Text>
            ),
          },
        ]}
      />
    </Card>
  );
}
