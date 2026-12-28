// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  Button,
  Card,
  Drawer,
  Empty,
  Input,
  InputNumber,
  Space,
  Table,
  Tooltip,
  Typography,
} from 'antd';
import type { TableProps } from 'antd';
import type { KbDatasetView } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import { SAMPLE_KEYS, type MergedHit } from './model';

export function BenchDrawer(props: {
  open: boolean;
  onClose: () => void;
  selectedDataset: KbDatasetView | null;
  query: string;
  onQueryChange: (query: string) => void;
  topK: number;
  onTopKChange: (topK: number) => void;
  searching: boolean;
  onRun: (sample?: string) => void;
  hasResults: boolean;
  noDocuments: boolean;
  canManage: boolean;
  onOpenImport: () => void;
  hits: MergedHit[];
  columns: TableProps<MergedHit>['columns'];
}) {
  return (
    <Drawer
      open={props.open}
      title={t('kb.context.bench')}
      size={980}
      onClose={props.onClose}
      destroyOnHidden
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        {props.selectedDataset ? (
          <Typography.Text type="secondary">
            {`${t('kb.bench.scope')}: ${props.selectedDataset.name}`}
          </Typography.Text>
        ) : null}
        <Space wrap>
          <Input
            aria-label={t('kb.bench.query')}
            value={props.query}
            onChange={(event) => props.onQueryChange(event.target.value)}
            placeholder={t('kb.bench.query')}
            style={{ width: 360 }}
            onPressEnter={() => props.onRun()}
          />
          <Tooltip title="1-50">
            <InputNumber
              min={1}
              max={50}
              value={props.topK}
              onChange={(value) => props.onTopKChange(value ?? 5)}
              prefix="topK"
              aria-label={t('kb.bench.topK')}
            />
          </Tooltip>
          <Button type="primary" loading={props.searching} onClick={() => props.onRun()}>
            {t('kb.bench.run')}
          </Button>
        </Space>
        {!props.hasResults ? (
          <Card size="small" title={t('kb.bench.samples')}>
            {props.noDocuments ? (
              <Empty description={t('kb.bench.noDocs')}>
                {props.canManage ? (
                  <Button type="primary" onClick={props.onOpenImport}>
                    {t('kb.context.import')}
                  </Button>
                ) : null}
              </Empty>
            ) : (
              <Space orientation="vertical" size={4}>
                {SAMPLE_KEYS.map((key) => (
                  <Button key={key} type="link" onClick={() => props.onRun(t(key))}>
                    {t(key)}
                  </Button>
                ))}
              </Space>
            )}
          </Card>
        ) : (
          <Table
            rowKey="key"
            size="small"
            loading={props.searching}
            dataSource={props.hits}
            {...(props.columns === undefined ? {} : { columns: props.columns })}
            pagination={false}
            scroll={{ x: 900 }}
            locale={{ emptyText: <Empty description={t('kb.bench.empty')} /> }}
          />
        )}
      </Space>
    </Drawer>
  );
}
