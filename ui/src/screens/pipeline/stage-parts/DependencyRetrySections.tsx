import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { Button, Input, Select, Space, Switch, Typography } from 'antd';
import type { PipelineStageWrite } from '../../../api/api';
import { t, type MessageKey } from '../../../i18n/i18n';
import { EDGE_WHEN_OPTIONS, isTerminalEdgeWhen } from '../graphModel';
import type { PatchStage } from './types';

const JOIN_MODES = ['ALL', 'ANY', 'QUORUM'] as const;
const RETRY_BACKOFF = ['FIXED', 'EXPONENTIAL'] as const;
const RETRY_ON = ['FAILED', 'TIMEOUT', 'ABNORMAL'] as const;

export function DependencyRetrySections(props: {
  stage: PipelineStageWrite;
  index: number;
  stages: PipelineStageWrite[];
  patch: PatchStage;
}) {
  const { stage, index, stages, patch } = props;
  const upstreams = stages.slice(0, index);
  const dependsOn = stage.dependsOn ?? [];
  const retry = stage.retry;
  return (
    <>
      <Typography.Text type="secondary">{t('pipelines.orchestration.dependsOn')}</Typography.Text>
      {dependsOn.map((dependency, dependencyIndex) => (
        // biome-ignore lint/suspicious/noArrayIndexKey: rows are fully controlled while editing and a row's identity is its position until it is removed.
        <Space key={`${dependency.stageKey}-${dependencyIndex}`} wrap>
          <Select
            aria-label={t('pipelines.orchestration.upstream')}
            style={{ minWidth: 220 }}
            popupMatchSelectWidth={false}
            value={dependency.stageKey}
            options={upstreams.map((row) => ({ value: row.stageKey, label: row.stageKey }))}
            onChange={(value) =>
              patch({
                dependsOn: dependsOn.map((row, i) =>
                  i === dependencyIndex ? { ...row, stageKey: value } : row,
                ),
              })
            }
          />
          <Select
            aria-label={t('pipelines.orchestration.when')}
            style={{ minWidth: 150 }}
            popupMatchSelectWidth={false}
            value={isTerminalEdgeWhen(dependency.when) ? (dependency.when ?? null) : null}
            placeholder={t('pipelines.orchestration.expression')}
            options={EDGE_WHEN_OPTIONS.map((option) => ({
              value: option,
              label: t(`pipelines.graph.when.${option}` as MessageKey),
            }))}
            onChange={(value) =>
              patch({
                dependsOn: dependsOn.map((row, i) =>
                  i === dependencyIndex ? { ...row, when: value } : row,
                ),
              })
            }
          />
          {!isTerminalEdgeWhen(dependency.when) ? (
            <Input
              style={{ width: 260 }}
              value={dependency.when ?? ''}
              placeholder="${build.outputs.ok}"
              onChange={(event) =>
                patch({
                  dependsOn: dependsOn.map((row, i) =>
                    i === dependencyIndex ? { ...row, when: event.target.value } : row,
                  ),
                })
              }
            />
          ) : null}
          <Button
            danger
            size="small"
            icon={<DeleteOutlined />}
            onClick={() => patch({ dependsOn: dependsOn.filter((_, i) => i !== dependencyIndex) })}
          />
        </Space>
      ))}
      <Button
        size="small"
        disabled={upstreams.length === 0}
        icon={<PlusOutlined />}
        onClick={() =>
          patch({
            dependsOn: [
              ...dependsOn,
              { stageKey: upstreams[upstreams.length - 1]?.stageKey ?? '', when: 'SUCCESS' },
            ],
          })
        }
      >
        {t('pipelines.orchestration.addDependency')}
      </Button>

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.join')}</Space.Addon>
          <Select
            aria-label={t('pipelines.orchestration.join')}
            style={{ minWidth: 150 }}
            popupMatchSelectWidth={false}
            value={stage.join?.mode ?? 'ALL'}
            options={JOIN_MODES.map((mode) => ({
              value: mode,
              label: t(`pipelines.joinMode.${mode}`),
            }))}
            onChange={(mode) =>
              patch({
                join: {
                  mode: mode as 'ALL' | 'ANY' | 'QUORUM',
                  quorum: mode === 'QUORUM' ? (stage.join?.quorum ?? 2) : null,
                  cancelRemaining: stage.join?.cancelRemaining ?? false,
                },
              })
            }
          />
        </Space.Compact>
        {(stage.join?.mode ?? 'ALL') === 'QUORUM' ? (
          <Space.Compact>
            <Space.Addon>{t('pipelines.orchestration.quorum')}</Space.Addon>
            <Input
              aria-label={t('pipelines.orchestration.quorum')}
              type="number"
              style={{ width: 80 }}
              value={stage.join?.quorum ?? 2}
              onChange={(event) =>
                patch({
                  join: {
                    mode: 'QUORUM',
                    quorum: Number(event.target.value),
                    cancelRemaining: stage.join?.cancelRemaining ?? false,
                  },
                })
              }
            />
          </Space.Compact>
        ) : null}
        <Space>
          {t('pipelines.orchestration.cancelRemaining')}
          <Switch
            checked={stage.join?.cancelRemaining ?? false}
            onChange={(value) =>
              patch({
                join: {
                  mode: stage.join?.mode ?? 'ALL',
                  quorum: stage.join?.quorum ?? null,
                  cancelRemaining: value,
                },
              })
            }
          />
        </Space>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.concurrencyKey')}</Space.Addon>
          <Input
            aria-label={t('pipelines.orchestration.concurrencyKey')}
            style={{ width: 200 }}
            value={stage.concurrencyKey ?? ''}
            onChange={(event) => patch({ concurrencyKey: event.target.value.trim() || null })}
          />
        </Space.Compact>
      </Space>

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.stageCondition')}</Space.Addon>
          <Input
            aria-label={t('pipelines.orchestration.stageCondition')}
            style={{ width: 260 }}
            value={stage.when ?? ''}
            placeholder="${params.canary}"
            onChange={(event) => patch({ when: event.target.value.trim() || null })}
          />
        </Space.Compact>
      </Space>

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
    </>
  );
}
