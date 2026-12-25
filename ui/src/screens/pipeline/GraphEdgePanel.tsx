// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DeleteOutlined } from '@ant-design/icons';
import { Button, Input, Select, Space, Typography } from 'antd';
import { t, type MessageKey } from '../../i18n/i18n';
import { EDGE_WHEN_OPTIONS, isTerminalEdgeWhen, type GraphEdge } from './graphModel';

export function GraphEdgePanel(props: {
  edge: GraphEdge;
  onCondition: (when: string) => void;
  onDelete: () => void;
}) {
  const edge = props.edge;
  return (
    <div className="pipeline-edge-panel">
      <Typography.Text strong>
        {t('pipelines.graph.edgeCondition')}: {edge.from} → {edge.to}
      </Typography.Text>
      <Space wrap>
        <Select
          style={{ minWidth: 150 }}
          value={isTerminalEdgeWhen(edge.when) ? (edge.when ?? null) : null}
          placeholder={t('pipelines.graph.edgeCustom')}
          onChange={(value: string) => props.onCondition(value)}
          options={EDGE_WHEN_OPTIONS.map((option) => ({
            value: option,
            label: t(`pipelines.graph.when.${option}` as MessageKey),
          }))}
        />
        {!isTerminalEdgeWhen(edge.when) ? (
          <Input
            style={{ width: 240 }}
            value={edge.when ?? ''}
            onChange={(event) => props.onCondition(event.target.value)}
            placeholder="${upstream.outputs.ok}"
          />
        ) : null}
        <Button danger icon={<DeleteOutlined />} onClick={props.onDelete}>
          {t('pipelines.graph.edgeDelete')}
        </Button>
      </Space>
    </div>
  );
}
