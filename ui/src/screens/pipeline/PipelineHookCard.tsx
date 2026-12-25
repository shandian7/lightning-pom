// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Card, InputNumber, Popconfirm, Space, Switch } from 'antd';
import { deletePipelineHook, rotatePipelineHookSecret, savePipelineHook } from '../../api/api';
import { t } from '../../i18n/i18n';
import type { PipelineTriggersModel } from './usePipelineTriggers';

export function PipelineHookCard(props: { model: PipelineTriggersModel }) {
  const model = props.model;
  const hook = model.triggers.find((trigger) => trigger.kind === 'HOOK');
  return (
    <Card size="small" title={t('pipelines.triggers.hook')}>
      <Space wrap align="end">
        <label htmlFor="hook-interval">
          {t('pipelines.triggers.interval')}
          <InputNumber
            id="hook-interval"
            aria-label={t('pipelines.triggers.interval')}
            min={0}
            value={model.hookInterval}
            onChange={(value) => model.setHookInterval(value ?? 0)}
          />
        </label>
        <Space>
          <span>{t('pipelines.enabled')}</span>
          <Switch checked={model.hookEnabled} onChange={model.setHookEnabled} />
        </Space>
        <Button
          type="primary"
          loading={model.busy}
          onClick={() =>
            void model.run(() =>
              savePipelineHook(model.definitionId, {
                enabled: model.hookEnabled,
                minIntervalSeconds: model.hookInterval,
              }),
            )
          }
        >
          {hook ? t('common.save') : t('pipelines.triggers.createHook')}
        </Button>
        {hook ? (
          <>
            <Popconfirm
              title={t('pipelines.triggers.rotateConfirm')}
              okText={t('pipelines.triggers.rotate')}
              cancelText={t('common.rethink')}
              okButtonProps={{ danger: true }}
              onConfirm={() => void model.run(() => rotatePipelineHookSecret(model.definitionId))}
            >
              <Button loading={model.busy}>{t('pipelines.triggers.rotate')}</Button>
            </Popconfirm>
            <Popconfirm
              title={t('pipelines.deleteNamedConfirm', {
                name: t('pipelines.triggers.hook'),
              })}
              onConfirm={() => void model.run(() => deletePipelineHook(model.definitionId))}
            >
              <Button danger>{t('pipelines.delete')}</Button>
            </Popconfirm>
          </>
        ) : null}
      </Space>
    </Card>
  );
}
