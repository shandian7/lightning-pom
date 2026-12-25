// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Descriptions, Space, Typography } from 'antd';
import type { CrossTenantRunView } from '../../../api/api';
import { IdentifierText } from '../../../components/IdentifierText';
import { t } from '../../../i18n/i18n';
import { when } from '../../../utils/time';
import { PipelineStatusTag } from '../PipelineStatusTag';

export function CrossTenantRunPanel(props: {
  run: CrossTenantRunView;
  loading: boolean;
  onRefresh: () => void;
  onBack: () => void;
}) {
  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Space wrap>
          <Button onClick={props.onBack}>{t('pipelines.crossTenant.backToPipelines')}</Button>
          <h2 className="lp-detail-title">{t('pipelines.crossTenant.title')}</h2>
          <PipelineStatusTag status={props.run.status} />
          <Button icon={<ReloadOutlined />} loading={props.loading} onClick={props.onRefresh} />
        </Space>
        <Descriptions
          column={1}
          size="small"
          items={[
            {
              key: 'id',
              label: t('pipelines.field.runId'),
              children: <IdentifierText id={props.run.id} copyable />,
            },
            {
              key: 'definition',
              label: t('pipelines.field.definitionId'),
              children: <IdentifierText id={props.run.definitionId} copyable />,
            },
            {
              key: 'error',
              label: t('pipelines.field.errorCode'),
              children: props.run.errorCode ?? '—',
            },
            {
              key: 'message',
              label: t('pipelines.field.errorMessage'),
              children: props.run.errorMessage ?? '—',
            },
            {
              key: 'started',
              label: t('pipelines.field.startedAt'),
              children: when(props.run.startedAtEpochMillis),
            },
            {
              key: 'ended',
              label: t('pipelines.field.endedAt'),
              children: when(props.run.endedAtEpochMillis),
            },
          ]}
        />
        {props.run.outputsAllowed ? (
          <div>
            <Typography.Text strong>{t('pipelines.field.outputs')}</Typography.Text>
            <pre style={{ maxHeight: 240, overflow: 'auto', margin: 'var(--lp-space-1) 0 0' }}>
              {JSON.stringify(props.run.outputs, null, 2)}
            </pre>
          </div>
        ) : (
          <Alert type="info" title={t('pipelines.crossTenant.outputsHidden')} />
        )}
      </Space>
    </Card>
  );
}
