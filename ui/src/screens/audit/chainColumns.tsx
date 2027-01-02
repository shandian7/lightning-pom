// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Descriptions, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { AuditEntry } from '../../api/api';
import { when } from '../../utils/time';
import { ActorName } from '../../components/ActorName';
import { actionLabel } from '../../components/auditLabels';
import { IdentifierText } from '../../components/IdentifierText';
import { t } from '../../i18n/i18n';
import { IpSourceCell } from './IpSource';

export function chainColumns(): TableProps<AuditEntry>['columns'] {
  return [
    { title: t('chain.seq'), dataIndex: 'seq', key: 'seq', width: 60 },
    {
      title: t('chain.occurredAt'),
      dataIndex: 'occurredAtEpochMillis',
      key: 'occurredAt',
      render: when,
      width: 170,
    },
    // One line each, clipped by the browser rather than by a slice: a UUID in a narrow column wrapped over five
    // lines in a real viewport, which made every row a paragraph and the table unreadable. The full value is
    // still in the DOM, and the expanded row carries it whole. Every column is given a width and the table is
    // allowed to scroll, because leaving one column unspecified handed the leftover 158px to the detail - the
    // only column written to be read - while the identifiers kept their full share.
    {
      title: t('chain.actor'),
      dataIndex: 'actor',
      key: 'actor',
      width: 150,
      // The badge only says where the handle came from; the handle itself always goes through ActorName,
      // so a long mcp: principal collapses like any other instead of printing its tail.
      render: (value: string) => (
        <Space size={4}>
          {value.startsWith('mcp:') ? <Tag color="purple">MCP</Tag> : null}
          <ActorName actor={value} />
        </Space>
      ),
    },
    {
      title: t('chain.action'),
      dataIndex: 'action',
      key: 'action',
      width: 150,
      render: (value: string) => actionLabel(value),
    },
    {
      title: t('chain.target'),
      dataIndex: 'target',
      key: 'target',
      width: 170,
      render: (value: string) =>
        value.length > 0 ? (
          <Typography.Text code ellipsis>
            {value}
          </Typography.Text>
        ) : (
          '—'
        ),
    },
    {
      title: t('common.detail'),
      dataIndex: 'detail',
      key: 'detail',
      width: 300,
      render: (value: string) =>
        value.length > 0 ? <Typography.Text ellipsis>{value}</Typography.Text> : '—',
    },
    {
      title: t('chain.source'),
      key: 'source',
      width: 220,
      render: (_: unknown, row: object) => <IpSourceCell entry={row as AuditEntry} />,
    },
    {
      title: t('chain.hash'),
      dataIndex: 'hash',
      key: 'hash',
      width: 120,
      // Present, not decorative: this column is why a reader does not have to trust this server. Pinned on the
      // right because the table is wider than the console and a scroll nobody can see is a column that is not
      // there - measured in a 1440 viewport, where the unpinning left it off screen.
      fixed: 'right',
      render: (value: string) => (
        <Typography.Text code ellipsis>
          {value}
        </Typography.Text>
      ),
    },
  ];
}

export function ChainRowDetail(props: { row: AuditEntry }) {
  const row = props.row;
  return (
    <Descriptions
      column={1}
      size="small"
      items={[
        { label: t('chain.eventId'), children: <IdentifierText id={row.id} copyable /> },
        {
          label: t('common.detail'),
          children: (
            <Typography.Paragraph
              style={{ marginBottom: 'var(--lp-space-0)', whiteSpace: 'pre-wrap' }}
            >
              {row.detail.length > 0 ? row.detail : t('common.empty')}
            </Typography.Paragraph>
          ),
        },
        {
          label: t('chain.rowHash'),
          children: (
            <Typography.Text code copyable>
              {row.hash}
            </Typography.Text>
          ),
        },
        {
          label: t('chain.prevHash'),
          children: (
            <Typography.Text code copyable>
              {row.prevHash}
            </Typography.Text>
          ),
        },
      ]}
    />
  );
}
