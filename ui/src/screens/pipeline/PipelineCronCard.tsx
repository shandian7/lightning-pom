// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Card, Input, InputNumber, Popconfirm, Select, Space, Switch } from 'antd';
import { deletePipelineCron, savePipelineCron } from '../../api/api';
import { t } from '../../i18n/i18n';
import { CRON_PRESETS, TIMEZONES, cronLooksValid } from './triggerModel';
import type { PipelineTriggersModel } from './usePipelineTriggers';

export function PipelineCronCard(props: { model: PipelineTriggersModel }) {
  const model = props.model;
  const cron = model.triggers.find((trigger) => trigger.kind === 'CRON');
  return (
    <Card size="small" title={t('pipelines.triggers.cron')}>
      <Space orientation="vertical" style={{ width: '100%' }}>
        <Space wrap align="end">
          <label htmlFor="cron-expression">
            {t('pipelines.triggers.expression')}
            <Input
              id="cron-expression"
              value={model.cronExpression}
              {...(model.cronError ? { status: 'error' as const } : {})}
              onChange={(event) => {
                model.setCronExpression(event.target.value);
                model.setCronError(null);
              }}
              placeholder="*/5 * * * *"
            />
          </label>
          <label htmlFor="cron-timezone">
            {t('pipelines.triggers.timezone')}
            <Select
              id="cron-timezone"
              aria-label={t('pipelines.triggers.timezone')}
              showSearch
              allowClear
              value={model.timezone || undefined}
              placeholder="UTC"
              options={TIMEZONES.map((zone) => ({ value: zone, label: zone }))}
              onChange={(value) => model.setTimezone(value ?? '')}
              style={{ minWidth: 180 }}
            />
          </label>
          <label htmlFor="cron-interval">
            {t('pipelines.triggers.interval')}
            <InputNumber
              id="cron-interval"
              aria-label={t('pipelines.triggers.interval')}
              min={0}
              value={model.cronInterval}
              onChange={(value) => model.setCronInterval(value ?? 0)}
            />
          </label>
          <Space>
            <span>{t('pipelines.enabled')}</span>
            <Switch checked={model.cronEnabled} onChange={model.setCronEnabled} />
          </Space>
          <Button
            type="primary"
            loading={model.busy}
            onClick={() => {
              if (!cronLooksValid(model.cronExpression)) {
                model.setCronError(t('pipelines.cron.invalid'));
                return;
              }
              model.setCronError(null);
              void model.run(() =>
                savePipelineCron(model.definitionId, {
                  cronExpression: model.cronExpression,
                  timezone: model.timezone,
                  enabled: model.cronEnabled,
                  minIntervalSeconds: model.cronInterval,
                }),
              );
            }}
          >
            {t('common.save')}
          </Button>
          {cron ? (
            <Popconfirm
              title={t('pipelines.deleteNamedConfirm', {
                name: t('pipelines.triggers.cron'),
              })}
              onConfirm={() => void model.run(() => deletePipelineCron(model.definitionId))}
            >
              <Button danger>{t('pipelines.delete')}</Button>
            </Popconfirm>
          ) : null}
        </Space>
        <Space wrap>
          {CRON_PRESETS.map((preset) => (
            <Button
              key={preset.key}
              size="small"
              onClick={() => {
                model.setCronExpression(preset.expression);
                model.setCronError(null);
              }}
            >
              {t(`pipelines.cron.preset.${preset.key}`)}
            </Button>
          ))}
          {model.cronError ? <Alert type="error" title={model.cronError} /> : null}
        </Space>
      </Space>
    </Card>
  );
}
