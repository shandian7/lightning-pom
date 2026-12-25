// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ArrowLeftOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Space } from 'antd';
import type { Failure } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { t } from '../../i18n/i18n';

/** A missing or refused definition read keeps the retry and the way back in one card. */
export function PipelineDefinitionFailureCard(props: {
  failure: Failure;
  onRetry: () => void;
  onBack: () => void;
}) {
  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <InlineFailures failures={[props.failure]} onRetry={props.onRetry} />
        <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
          {t('pipelines.title')}
        </Button>
      </Space>
    </Card>
  );
}

/** A definition the caller may not open answers with the permission sentence and a close action. */
export function PipelineDefinitionDeniedCard(props: { onBack: () => void }) {
  return (
    <Alert
      type="error"
      action={<Button onClick={props.onBack}>{t('common.close')}</Button>}
      title={t('permission.denied')}
    />
  );
}
