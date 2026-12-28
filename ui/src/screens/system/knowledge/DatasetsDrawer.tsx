// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined } from '@ant-design/icons';
import { Button, Drawer, Table } from 'antd';
import type { TableProps } from 'antd';
import type { KbDatasetView } from '../../../api/api';
import { t } from '../../../i18n/i18n';

export function DatasetsDrawer(props: {
  open: boolean;
  onClose: () => void;
  datasets: KbDatasetView[];
  loading: boolean;
  columns: TableProps<KbDatasetView>['columns'];
  onCreate: () => void;
}) {
  return (
    <Drawer
      open={props.open}
      title={t('kb.context.manage')}
      size={720}
      onClose={props.onClose}
      extra={
        <Button icon={<PlusOutlined />} onClick={props.onCreate}>
          {t('kb.dataset.create')}
        </Button>
      }
    >
      <Table
        rowKey="id"
        size="small"
        loading={props.loading}
        dataSource={props.datasets}
        {...(props.columns === undefined ? {} : { columns: props.columns })}
        pagination={false}
      />
    </Drawer>
  );
}
