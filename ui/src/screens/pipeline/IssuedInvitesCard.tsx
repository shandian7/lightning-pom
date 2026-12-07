import { useCallback, useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, Empty, Popconfirm, Space, Tag } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { isFailure, type Failure } from '../../api/core';
import {
  listMyCrossTenantInvites,
  revokeCrossTenantInvite,
  type IssuedInviteView,
} from '../../api/crossTenantInvites';
import { t, type MessageKey } from '../../i18n/i18n';
import { when } from '../../utils/time';
import type { Reporter } from '../../components/FailureAlert';

/**
 * The codes this tenant has minted - what is still waiting, what was used up, what lapsed.
 *
 * <p>It deliberately cannot show a code: the plaintext existed once, on the creation answer, and only its
 * hash was stored. An operator who lost one mints another rather than reading it back here.
 */
export function IssuedInvitesCard(props: {
  report: Reporter;
  /** Fired after a successful revoke so the grant/share tables can forget anything the code would have made. */
  onChanged?: () => void;
}): React.JSX.Element {
  const [rows, setRows] = useState<IssuedInviteView[]>([]);
  const [loading, setLoading] = useState(true);
  const [failure, setFailure] = useState<Failure | null>(null);

  const load = useCallback(() => {
    setLoading(true);
    void listMyCrossTenantInvites(1, 20).then((answer) => {
      if (isFailure(answer)) {
        setFailure(answer);
        setRows([]);
      } else {
        setRows(answer.records);
        setFailure(null);
      }
      setLoading(false);
    });
  }, []);

  useEffect(load, [load]);

  const revoke = useCallback(
    (invite: IssuedInviteView) => {
      void revokeCrossTenantInvite(invite.id).then((answer) => {
        if (isFailure(answer)) {
          setFailure(answer);
          return;
        }
        load();
        props.onChanged?.();
      });
    },
    [load, props.onChanged],
  );

  const columns: ColumnsType<IssuedInviteView> = useMemo(
    () => [
      {
        title: t('pipelines.grants.invites.type'),
        key: 'inviteType',
        width: 140,
        render: (_: unknown, row: IssuedInviteView) =>
          t(
            row.inviteType === 'GRANT'
              ? 'pipelines.grants.invites.type.GRANT'
              : 'pipelines.grants.invites.type.TEMPLATE_SHARE',
          ),
      },
      {
        title: t('pipelines.grants.invites.side'),
        key: 'offeredSide',
        width: 90,
        render: (_: unknown, row: IssuedInviteView) =>
          row.offeredSide === null
            ? '—'
            : t(
                row.offeredSide === 'UPSTREAM'
                  ? 'pipelines.grants.invites.side.upstream'
                  : 'pipelines.grants.invites.side.downstream',
              ),
      },
      {
        title: t('pipelines.grants.invites.state'),
        key: 'state',
        width: 110,
        render: (_: unknown, row: IssuedInviteView) => (
          <Tag color={stateColor(row.state)}>{t(stateKey(row.state))}</Tag>
        ),
      },
      {
        title: t('pipelines.grants.invites.uses'),
        key: 'uses',
        width: 110,
        render: (_: unknown, row: IssuedInviteView) =>
          t('pipelines.grants.invites.uses', { used: row.usedCount, max: row.maxUses }),
      },
      {
        title: t('pipelines.grants.invites.expires'),
        key: 'expiresAtEpochMillis',
        width: 180,
        render: (_: unknown, row: IssuedInviteView) => when(row.expiresAtEpochMillis),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        width: 90,
        render: (_: unknown, row: IssuedInviteView) =>
          row.state !== 'PENDING' ? null : (
            <Popconfirm
              title={t('pipelines.grants.invites.revokeConfirm')}
              okText={t('pipelines.grants.invites.revokeOk')}
              cancelText={t('common.cancel')}
              onConfirm={() => revoke(row)}
            >
              <Button size="small" danger>
                {t('pipelines.grants.invites.revoke')}
              </Button>
            </Popconfirm>
          ),
      },
    ],
    [t, stateColor, stateKey, when, revoke],
  );

  return (
    <Card
      title={t('pipelines.grants.invites.title')}
      extra={
        <Button size="small" onClick={load} disabled={loading}>
          {t('common.refresh')}
        </Button>
      }
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <Alert type="info" showIcon message={t('pipelines.grants.invites.hint')} />
        <InlineFailures failures={[failure]} onRetry={load} />
        <ReadableTable
          tableId="issued-invites"
          reading={rows}
          loading={loading}
          columns={columns}
          rowKey="id"
          emptyText={<Empty description={t('pipelines.grants.invites.empty')} />}
          size="small"
        />
      </Space>
    </Card>
  );
}

function stateKey(state: IssuedInviteView['state']): MessageKey {
  switch (state) {
    case 'PENDING':
      return 'pipelines.grants.invites.state.PENDING';
    case 'REDEEMED':
      return 'pipelines.grants.invites.state.REDEEMED';
    case 'EXPIRED':
      return 'pipelines.grants.invites.state.EXPIRED';
    default:
      return 'pipelines.grants.invites.state.REVOKED';
  }
}

function stateColor(state: IssuedInviteView['state']): string {
  switch (state) {
    case 'PENDING':
      return 'processing';
    case 'REDEEMED':
      return 'success';
    case 'EXPIRED':
      return 'warning';
    default:
      return 'default';
  }
}
