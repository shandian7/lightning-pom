// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ArrowLeftOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Space, Spin } from 'antd';
import { t } from '../../i18n/i18n';
import { usePermissions } from '../../permissions/PermissionProvider';
import { PipelineLimitsAdmin } from './AdmissionLimitsAdmin';
import { PipelineQueueAdmin } from './AdmissionQueueAdmin';

export function PipelineAdmission(props: { onBack: () => void }) {
  const permissions = usePermissions();
  if (!permissions.loaded) return <Spin />;
  if (!permissions.can('MANAGE_PIPELINE_QUOTA')) {
    return (
      <Card>
        <Alert type="warning" title={t('pipelines.admission.platformOnly')} />
        <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
          {t('pipelines.admission.back')}
        </Button>
      </Card>
    );
  }
  return (
    <Space orientation="vertical" size={16} style={{ width: '100%' }}>
      <Space wrap>
        <h2 className="lp-detail-title">{t('pipelines.admission.title')}</h2>
        <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
          {t('pipelines.admission.back')}
        </Button>
      </Space>
      <PipelineQueueAdmin />
      <PipelineLimitsAdmin />
    </Space>
  );
}
