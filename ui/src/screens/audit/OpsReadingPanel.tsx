// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Descriptions, Divider, Tag, Typography } from 'antd';
import type { OpsSummary, OpsWatch } from '../../api/api';
import { t } from '../../i18n/i18n';

export type OpsReading = { view: 'summary'; data: OpsSummary } | { view: 'watch'; data: OpsWatch };

/** The read-only result body of the ops card: floor notice, account/machine/transfer counts and flags. */
export function OpsReadingPanel(props: { reading: OpsReading }) {
  const { reading } = props;
  return (
    <>
      {reading.view === 'watch' ? (
        <Typography.Paragraph type="secondary" style={{ marginTop: 'var(--lp-space-0)' }}>
          {t('ops.watchExplainer')}
        </Typography.Paragraph>
      ) : null}
      {!reading.data.complete ? (
        <Alert
          type="info"
          showIcon
          title={t('ops.floorNotice')}
          style={{ marginBottom: 'var(--lp-space-3)' }}
        />
      ) : null}
      {reading.view === 'summary' ? (
        <>
          <Descriptions
            size="small"
            column={2}
            title={t('ops.accounts')}
            items={[
              { label: t('ops.members'), children: reading.data.members },
              { label: t('ops.activeOwners'), children: reading.data.activeOwners },
              { label: t('ops.cannotSignIn'), children: reading.data.cannotSignIn },
              {
                label: t('account.owingPasswordChange'),
                children: reading.data.owingPasswordChange,
              },
            ]}
          />
          <Typography.Paragraph type="secondary" style={{ margin: 'var(--lp-space-1) 0 0' }}>
            {t('ops.ownerExplainer', { agents: reading.data.agents })}
          </Typography.Paragraph>
          <Divider style={{ margin: 'var(--lp-space-3) 0' }} />
        </>
      ) : null}
      <Descriptions
        size="small"
        column={3}
        title={t('ops.machinesTitle', { minutes: reading.data.staleMinutes })}
        items={[
          { label: t('common.active'), children: reading.data.agents },
          { label: t('common.revoked'), children: reading.data.revokedAgents },
          { label: t('ops.stale'), children: reading.data.staleAgents },
        ]}
      />
      <Divider style={{ margin: 'var(--lp-space-3) 0' }} />
      <Descriptions
        size="small"
        column={3}
        title={t('ops.transfers')}
        items={[
          {
            label: t('ops.inFlight'),
            children: floor(reading.data.complete, reading.data.inFlightTransfers),
          },
          {
            label: t('ops.cancelRequested'),
            children: floor(reading.data.complete, reading.data.cancelRequestedTransfers),
          },
          {
            label: t('ops.stalledInFlight'),
            children: floor(reading.data.complete, reading.data.stalledInFlightTransfers),
          },
        ]}
      />
      <Typography.Text
        type="secondary"
        style={{
          fontSize: 'var(--lp-font-xs)',
          display: 'block',
          marginTop: 'var(--lp-space-2)',
        }}
      >
        {t('ops.expiredInstructions', {
          count: reading.data.expiredAbortInstructions,
        })}
      </Typography.Text>
      <Typography.Text
        type={reading.data.auditGaps > 0 ? 'danger' : 'secondary'}
        style={{
          fontSize: 'var(--lp-font-xs)',
          display: 'block',
          marginTop: 'var(--lp-space-1)',
        }}
      >
        {t('ops.auditGaps', { count: reading.data.auditGaps })}
      </Typography.Text>
      <div style={{ marginTop: 'var(--lp-space-3)' }}>
        {reading.data.judged ? (
          reading.data.flags.length === 0 ? (
            <Tag color="green">{t('ops.judgedClean')}</Tag>
          ) : (
            reading.data.flags.map((flag) => (
              <Alert
                key={flag}
                type="warning"
                showIcon
                title={t('ops.flag')}
                description={<Typography.Text code>{flag}</Typography.Text>}
                style={{ marginBottom: 'var(--lp-space-2)' }}
              />
            ))
          )
        ) : (
          <Typography.Text type="secondary">{t('ops.unjudged')}</Typography.Text>
        )}
      </div>
    </>
  );
}

function floor(complete: boolean, value: number): string {
  return complete ? String(value) : `≥ ${value}`;
}
