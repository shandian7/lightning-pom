// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Descriptions, Space, Tag, Typography } from 'antd';
import { InlineFailures } from '../../components/InlineFailures';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { PipelineCronCard } from './PipelineCronCard';
import { PipelineHookCard } from './PipelineHookCard';
import { TriggerSecretModal } from './TriggerSecretModal';
import { usePipelineTriggers } from './usePipelineTriggers';

export function PipelineTriggers(props: { definitionId: string }) {
  const model = usePipelineTriggers(props.definitionId);
  const cron = model.triggers.find((trigger) => trigger.kind === 'CRON');
  const hook = model.triggers.find((trigger) => trigger.kind === 'HOOK');

  return (
    <Card
      title={t('pipelines.triggers.title')}
      extra={
        <Button
          icon={<ReloadOutlined />}
          loading={model.busy}
          onClick={() => void model.reload()}
        />
      }
    >
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <InlineFailures failures={[model.readFailure]} onRetry={() => void model.reload()} />
        <Can action="READ_PIPELINE_DETAILS">
          <Descriptions
            column={2}
            items={[
              {
                key: 'cron',
                label: t('pipelines.triggers.cron'),
                children: cron
                  ? `${cron.cronExpression} · ${cron.timezone} · ${
                      cron.enabled ? t('pipelines.enabled') : t('pipelines.disabled')
                    }`
                  : t('pipelines.triggers.none'),
              },
              {
                key: 'hook',
                label: t('pipelines.triggers.hook'),
                children: hook ? (
                  <Space.Compact>
                    <Typography.Text
                      code
                      copyable={{
                        text: `${window.location.origin}/api/v1/pipeline-hooks/${hook.id}`,
                      }}
                    >
                      {`${window.location.origin}/api/v1/pipeline-hooks/${hook.id}`}
                    </Typography.Text>
                    <Tag color={hook.enabled ? 'success' : 'default'}>
                      {hook.enabled ? t('pipelines.enabled') : t('pipelines.disabled')}
                    </Tag>
                  </Space.Compact>
                ) : (
                  t('pipelines.triggers.none')
                ),
              },
            ]}
          />
        </Can>
        <Can action="MANAGE_PIPELINE_TRIGGERS">
          <PipelineCronCard model={model} />
          <PipelineHookCard model={model} />
        </Can>
      </Space>
      <TriggerSecretModal
        secret={model.secret}
        secretCopied={model.secretCopied}
        onCopied={() => model.setSecretCopied(true)}
        onClose={() => model.setSecret(null)}
      />
    </Card>
  );
}
