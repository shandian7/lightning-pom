// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Input, Select, Space, Switch } from 'antd';
import type { PipelineStageWrite } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import type { PatchStage } from './types';

const RETRY_BACKOFF = ['FIXED', 'EXPONENTIAL'] as const;
const RETRY_ON = ['FAILED', 'TIMEOUT', 'ABNORMAL'] as const;

export function RetrySection(props: { stage: PipelineStageWrite; patch: PatchStage }) {
  const { stage, patch } = props;
  const retry = stage.retry;
  return (
    <Space wrap>
      <Space.Compact>
        <Space.Addon>{t('pipelines.orchestration.retry')}</Space.Addon>
        <Switch
          checked={retry != null}
          onChange={(value) =>
            patch({
              retry: value
                ? {
                    maxAttempts: 2,
                    backoff: 'FIXED',
                    initialDelaySeconds: 5,
                    maxDelaySeconds: 60,
                    retryOn: ['FAILED'],
                  }
                : null,
            })
          }
        />
      </Space.Compact>
      {retry ? (
        <>
          <Space.Compact>
            <Space.Addon>{t('pipelines.orchestration.maxAttempts')}</Space.Addon>
            <Input
              aria-label={t('pipelines.orchestration.maxAttempts')}
              type="number"
              style={{ width: 70 }}
              value={retry.maxAttempts}
              onChange={(event) =>
                patch({
                  retry: { ...retry, maxAttempts: Number(event.target.value) },
                })
              }
            />
          </Space.Compact>
          <Select
            aria-label={t('pipelines.orchestration.retryBackoff')}
            style={{ minWidth: 160 }}
            popupMatchSelectWidth={false}
            value={retry.backoff}
            options={RETRY_BACKOFF.map((mode) => ({
              value: mode,
              label: t(`pipelines.retryBackoff.${mode}`),
            }))}
            onChange={(backoff) =>
              patch({ retry: { ...retry, backoff: backoff as 'FIXED' | 'EXPONENTIAL' } })
            }
          />
          <Space.Compact>
            <Space.Addon>{t('pipelines.orchestration.initialDelay')}</Space.Addon>
            <Input
              aria-label={t('pipelines.orchestration.initialDelay')}
              type="number"
              style={{ width: 70 }}
              value={retry.initialDelaySeconds}
              onChange={(event) =>
                patch({
                  retry: { ...retry, initialDelaySeconds: Number(event.target.value) },
                })
              }
            />
          </Space.Compact>
          <Space.Compact>
            <Space.Addon>{t('pipelines.orchestration.maxDelay')}</Space.Addon>
            <Input
              aria-label={t('pipelines.orchestration.maxDelay')}
              type="number"
              style={{ width: 70 }}
              value={retry.maxDelaySeconds}
              onChange={(event) =>
                patch({
                  retry: { ...retry, maxDelaySeconds: Number(event.target.value) },
                })
              }
            />
          </Space.Compact>
          <Select
            aria-label={t('pipelines.orchestration.retryOnChoice')}
            mode="multiple"
            style={{ minWidth: 180 }}
            popupMatchSelectWidth={false}
            value={retry.retryOn}
            options={RETRY_ON.map((mode) => ({
              value: mode,
              label: t(`pipelines.retryOn.${mode}`),
            }))}
            onChange={(retryOn) =>
              patch({
                retry: {
                  ...retry,
                  retryOn: retryOn as Array<'FAILED' | 'TIMEOUT' | 'ABNORMAL'>,
                },
              })
            }
          />
        </>
      ) : null}
    </Space>
  );
}
