// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Card, Typography } from 'antd';
import { useMemo } from 'react';
import { IdentifierText } from '../../components/IdentifierText';
import { ReadableTable } from '../../components/ReadableTable';
import type { TableProps } from 'antd';
import { when } from '../../utils/time';
import type { FormerMembers } from '../../api/api';
import { t } from '../../i18n/i18n';

type FormerMember = FormerMembers['members'][number];

/**
 * The roster of departed members, read from the audit trail. Its one action prefills the grant form
 * above it with the former member's identity, so re-onboarding is a pick rather than a paste.
 */
export function FormerMembersCard(props: {
  former: FormerMembers | null;
  onFill: (row: FormerMember) => void;
}) {
  const columns: TableProps<FormerMember>['columns'] = useMemo(
    () => [
      { title: t('org.members.loginName'), dataIndex: 'loginName', key: 'loginName' },
      { title: t('org.members.displayName'), dataIndex: 'displayName', key: 'displayName' },
      {
        title: t('org.members.id'),
        dataIndex: 'id',
        key: 'id',
        render: (value: string) => <IdentifierText id={value} copyable />,
      },
      {
        title: t('org.members.formerRemovedAt'),
        dataIndex: 'removedAtEpochMillis',
        key: 'removedAt',
        render: when,
      },
      {
        title: t('common.actions'),
        key: 'fill',
        width: 140,
        render: (_: unknown, row: FormerMember) => (
          <Button size="small" onClick={() => props.onFill(row)}>
            {t('org.members.formerFill')}
          </Button>
        ),
      },
    ],
    [t, when, props.onFill],
  );
  return (
    <Card
      size="small"
      title={t('org.members.formerTitle')}
      style={{ marginTop: 'var(--lp-space-3)' }}
    >
      <Typography.Paragraph type="secondary">
        {t('org.members.formerExplainer')}
      </Typography.Paragraph>
      <ReadableTable
        tableId="org-former-members"
        rowKey="id"
        size="small"
        // The roster of departed members reads from the audit trail and is bounded only by the server's
        // read cap, so the table paginates locally instead of trusting the answer to stay small.
        pagination={{
          pageSize: 10,
          showSizeChanger: true,
          pageSizeOptions: [10, 20, 50, 100],
          hideOnSinglePage: true,
        }}
        scroll={{ x: 720 }}
        columns={columns}
        reading={props.former?.members ?? null}
        unreadText={t('org.members.formerUnread')}
        emptyText={t('org.members.formerEmpty')}
      />
      {props.former !== null && !props.former.complete ? (
        <Typography.Paragraph
          type="secondary"
          style={{ marginTop: 'var(--lp-space-2)', marginBottom: 'var(--lp-space-0)' }}
        >
          {t('org.members.formerIncomplete', { read: props.former.eventsRead })}
        </Typography.Paragraph>
      ) : null}
    </Card>
  );
}
