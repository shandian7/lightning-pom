// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { SearchOutlined } from '@ant-design/icons';
import { Drawer, Empty, Input, Space, Table } from 'antd';
import type { KbChunkView, KbDocumentView } from '../../../api/api';
import { t } from '../../../i18n/i18n';

export function ChunksDrawer(props: {
  document: KbDocumentView | null;
  onClose: () => void;
  query: string;
  onQueryChange: (query: string) => void;
  loading: boolean;
  chunks: KbChunkView[];
}) {
  return (
    <Drawer
      open={props.document !== null}
      title={
        props.document ? `${t('kb.chunks.title')}: ${props.document.title}` : t('kb.chunks.title')
      }
      size={720}
      onClose={props.onClose}
      destroyOnHidden
    >
      <Space orientation="vertical" size={8} style={{ width: '100%' }}>
        <Input
          allowClear
          prefix={<SearchOutlined />}
          placeholder={t('kb.chunks.search')}
          value={props.query}
          onChange={(event) => props.onQueryChange(event.target.value)}
        />
        <Table
          rowKey="id"
          size="small"
          loading={props.loading}
          dataSource={props.chunks}
          pagination={false}
          columns={[
            { title: '#', dataIndex: 'ordinal', width: 50 },
            { title: t('kb.column.title'), dataIndex: 'heading', width: 180, ellipsis: true },
            { title: t('kb.column.content'), dataIndex: 'content', ellipsis: true },
            { title: 'tokens', dataIndex: 'tokenCount', width: 80 },
          ]}
          locale={{ emptyText: <Empty description={t('kb.chunks.empty')} /> }}
        />
      </Space>
    </Drawer>
  );
}
