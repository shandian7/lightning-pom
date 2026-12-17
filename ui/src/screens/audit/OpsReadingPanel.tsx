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
          <Descriptions size="small" column={2} title={t('ops.accounts')}>
            <Descriptions.Item label={t('ops.members')}>{reading.data.members}</Descriptions.Item>
            <Descriptions.Item label={t('ops.activeOwners')}>
              {reading.data.activeOwners}
            </Descriptions.Item>
            <Descriptions.Item label={t('ops.cannotSignIn')}>
              {reading.data.cannotSignIn}
            </Descriptions.Item>
            <Descriptions.Item label={t('account.owingPasswordChange')}>
              {reading.data.owingPasswordChange}
            </Descriptions.Item>
          </Descriptions>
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
      >
        <Descriptions.Item label={t('common.active')}>{reading.data.agents}</Descriptions.Item>
        <Descriptions.Item label={t('common.revoked')}>
          {reading.data.revokedAgents}
        </Descriptions.Item>
        <Descriptions.Item label={t('ops.stale')}>{reading.data.staleAgents}</Descriptions.Item>
      </Descriptions>
      <Divider style={{ margin: 'var(--lp-space-3) 0' }} />
      <Descriptions size="small" column={3} title={t('ops.transfers')}>
        <Descriptions.Item label={t('ops.inFlight')}>
          {floor(reading.data.complete, reading.data.inFlightTransfers)}
        </Descriptions.Item>
        <Descriptions.Item label={t('ops.cancelRequested')}>
          {floor(reading.data.complete, reading.data.cancelRequestedTransfers)}
        </Descriptions.Item>
        <Descriptions.Item label={t('ops.stalledInFlight')}>
          {floor(reading.data.complete, reading.data.stalledInFlightTransfers)}
        </Descriptions.Item>
      </Descriptions>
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
