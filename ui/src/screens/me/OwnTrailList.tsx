// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Typography } from 'antd';
import type { TableProps } from 'antd';
import { useMemo } from 'react';
import { isFailure, type Failure, type OwnEvent, type OwnTrail } from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { actionLabel } from '../../components/auditLabels';
import { when } from '../../utils/time';
import { t } from '../../i18n/i18n';

/**
 * The account's own trail on the signed-in screen: the same read the rotate card uses, listed rather than
 * summarised. Action strings stay as the platform writes them - the audit screen renders the same vocabulary the
 * same way, and translating a vocabulary is how two screens end up calling one event by two names.
 *
 * The read itself is bounded: it walks from the newest end and keeps at most fifty own rows, so this list
 * renders what came back - the render-side cap added when the read was unbounded is gone with its reason.
 * Like the rotate card, nothing renders while the read is in flight. An empty complete read is not a state this
 * screen can reach - a complete walk reached the chain's oldest end, where this account's own creation row lives -
 * so if it somehow happens, the truncated note (when there is one) renders alone and silence says the rest.
 */
export function OwnTrailList(props: { reading: OwnTrail | Failure | null }) {
  // Hooks first: the component has early returns below, and a hook after one would break the
  // same-order-every-render rule.
  const columns: TableProps<OwnEvent>['columns'] = useMemo(
    () => [
      {
        title: t('me.trailAction'),
        dataIndex: 'action',
        key: 'action',
        width: 230,
        render: (value: string) => actionLabel(value),
      },
      {
        title: t('me.trailAt'),
        dataIndex: 'occurredAtEpochMillis',
        key: 'occurredAt',
        width: 200,
        render: when,
      },
      {
        title: t('me.trailBy'),
        key: 'by',
        width: 220,
        render: (_: unknown, event: OwnEvent) => event.actorDisplayName ?? event.actor,
      },
    ],
    [t, actionLabel, when],
  );
  if (props.reading === null) {
    return null;
  }
  if (isFailure(props.reading)) {
    return (
      <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
        {t('me.trailUnavailable')}
      </Typography.Paragraph>
    );
  }
  const truncated = props.reading.complete ? null : (
    <Typography.Paragraph
      type="secondary"
      style={{ marginTop: 'var(--lp-space-2)', marginBottom: 'var(--lp-space-0)' }}
    >
      {t('me.trailTruncated', { read: props.reading.eventsRead })}
    </Typography.Paragraph>
  );
  if (props.reading.events.length === 0) {
    return truncated;
  }
  return (
    <>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-2)' }}>
        {t('me.trailTitle')}
      </Typography.Paragraph>
      <ReadableTable
        tableId="own-trail"
        size="small"
        pagination={false}
        rowKey="seq"
        columns={columns}
        reading={props.reading.events}
        emptyText={t('me.trail.empty')}
        scroll={{ x: 640 }}
      />
      {truncated}
    </>
  );
}
