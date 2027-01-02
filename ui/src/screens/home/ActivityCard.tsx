// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Card, Empty, Tag } from 'antd';
import type { AuditEntry } from '../../api/api';
import { ReadableTable, tableColumnOptions } from '../../components/ReadableTable';
import { TableSettingsButton } from '../../components/TableToolbar';
import { useTablePreferences } from '../../hooks/useTablePreferences';
import { t } from '../../i18n/i18n';
import { IpSourceCell } from '../audit/IpSource';
import { when } from '../../utils/time';
import { ActorName, actionLabel } from './activityLabel';
import { Pending } from './Pending';

/** The activity list shares its column preferences with the settings door parked in the card header. */
const ACTIVITY_TABLE_ID = 'home-activity';

export function ActivityCard(props: { loading: boolean; entries: AuditEntry[] | null }) {
  const { prefs, update, reset } = useTablePreferences(ACTIVITY_TABLE_ID);
  // Resolve labels during render so a language or pseudo-localisation switch updates the table headings.
  const activityColumns = [
    {
      title: t('chain.occurredAt'),
      dataIndex: 'occurredAtEpochMillis',
      key: 'at',
      width: 170,
      render: when,
    },
    {
      title: t('chain.actor'),
      dataIndex: 'actor',
      key: 'actor',
      width: 180,
      ellipsis: true,
      render: (actor: string) => <ActorName actor={actor} />,
    },
    {
      title: t('chain.action'),
      dataIndex: 'action',
      key: 'action',
      render: (action: string) => <Tag className="lp-chain-action">{actionLabel(action)}</Tag>,
    },
    { title: t('chain.target'), dataIndex: 'target', key: 'target', ellipsis: true },
    {
      title: t('chain.source'),
      key: 'source',
      width: 220,
      render: (_: unknown, row: object) => <IpSourceCell entry={row as AuditEntry} />,
    },
  ];

  return (
    <Card
      className="lp-section-gap"
      title={t('home.activity.title')}
      extra={
        <TableSettingsButton
          columns={tableColumnOptions([...activityColumns])}
          prefs={prefs}
          update={update}
          reset={reset}
        />
      }
    >
      {props.entries === null ? (
        <Pending loading={props.loading} rows={6}>
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('home.unread')} />
        </Pending>
      ) : (
        <ReadableTable<AuditEntry>
          tableId={ACTIVITY_TABLE_ID}
          tableUi={false}
          cardView
          rowKey="seq"
          size="small"
          pagination={false}
          columns={[...activityColumns]}
          reading={props.entries}
          emptyText={t('home.activity.empty')}
          scroll={{ x: 760 }}
        />
      )}
    </Card>
  );
}
