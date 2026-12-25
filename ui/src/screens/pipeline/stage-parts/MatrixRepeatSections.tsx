// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Collapse, Input, Select, Space, Switch } from 'antd';
import type { PipelineStageWrite } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import { JsonInput } from './common';
import type { PatchStage } from './types';

const MATRIX_FAILURE_MODES = ['ALL', 'QUORUM', 'ANY'] as const;
const MATRIX_COLLECT = ['LIST', 'MAP', 'FIRST'] as const;
const REPEAT_MODES = ['FOR_EACH', 'WHILE'] as const;

export function MatrixRepeatSections(props: { stage: PipelineStageWrite; patch: PatchStage }) {
  const { stage, patch } = props;
  const matrix = stage.matrix;
  const repeat = stage.repeat;
  return (
    <>
      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.matrix')}</Space.Addon>
          <Switch
            checked={matrix != null}
            onChange={(value) =>
              patch({
                matrix: value
                  ? { axes: {}, maxInstances: 8, failureMode: 'ALL', collect: 'LIST' }
                  : null,
              })
            }
          />
        </Space.Compact>
        {matrix ? (
          <>
            <Space.Compact>
              <Space.Addon>{t('pipelines.orchestration.matrixMaxInstances')}</Space.Addon>
              <Input
                aria-label={t('pipelines.orchestration.matrixMaxInstances')}
                type="number"
                style={{ width: 70 }}
                value={matrix.maxInstances}
                onChange={(event) =>
                  patch({
                    matrix: { ...matrix, maxInstances: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Select
              aria-label={t('pipelines.orchestration.matrixFailureMode')}
              style={{ minWidth: 150 }}
              popupMatchSelectWidth={false}
              value={matrix.failureMode}
              options={MATRIX_FAILURE_MODES.map((mode) => ({
                value: mode,
                label: t(`pipelines.matrixFailureMode.${mode}`),
              }))}
              onChange={(failureMode) =>
                patch({
                  matrix: {
                    ...matrix,
                    failureMode: failureMode as 'ALL' | 'QUORUM' | 'ANY',
                  },
                })
              }
            />
            <Select
              aria-label={t('pipelines.orchestration.matrixCollect')}
              style={{ minWidth: 140 }}
              popupMatchSelectWidth={false}
              value={matrix.collect}
              options={MATRIX_COLLECT.map((mode) => ({
                value: mode,
                label: t(`pipelines.matrixCollect.${mode}`),
              }))}
              onChange={(collect) =>
                patch({
                  matrix: { ...matrix, collect: collect as 'LIST' | 'MAP' | 'FIRST' },
                })
              }
            />
          </>
        ) : null}
      </Space>
      {matrix ? (
        <Collapse
          size="small"
          items={[
            {
              key: 'matrix-json',
              label: t('pipelines.orchestration.jsonDetails'),
              children: (
                <Space wrap>
                  <JsonInput
                    label={t('pipelines.orchestration.matrixAxes')}
                    value={matrix.axes}
                    onChange={(value) =>
                      patch({
                        matrix: {
                          ...matrix,
                          axes: (value ?? {}) as Record<string, unknown>,
                        },
                      })
                    }
                  />
                  <JsonInput
                    label={t('pipelines.orchestration.matrixInclude')}
                    value={matrix.include ?? null}
                    onChange={(value) =>
                      patch({
                        matrix: {
                          ...matrix,
                          include: Array.isArray(value)
                            ? (value as Array<Record<string, unknown>>)
                            : undefined,
                        },
                      })
                    }
                  />
                  <JsonInput
                    label={t('pipelines.orchestration.matrixExclude')}
                    value={matrix.exclude ?? null}
                    onChange={(value) =>
                      patch({
                        matrix: {
                          ...matrix,
                          exclude: Array.isArray(value)
                            ? (value as Array<Record<string, unknown>>)
                            : undefined,
                        },
                      })
                    }
                  />
                </Space>
              ),
            },
          ]}
        />
      ) : null}

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.repeat')}</Space.Addon>
          <Switch
            checked={repeat != null}
            onChange={(value) =>
              patch({
                repeat: value
                  ? { mode: 'FOR_EACH', maxIterations: 100, maxParallel: 1, failureMode: 'ALL' }
                  : null,
              })
            }
          />
        </Space.Compact>
        {repeat ? (
          <>
            <Select
              aria-label={t('pipelines.orchestration.repeat')}
              style={{ minWidth: 150 }}
              popupMatchSelectWidth={false}
              value={repeat.mode}
              options={REPEAT_MODES.map((mode) => ({
                value: mode,
                label: t(`pipelines.repeatMode.${mode}`),
              }))}
              onChange={(mode) =>
                patch({ repeat: { ...repeat, mode: mode as 'FOR_EACH' | 'WHILE' } })
              }
            />
            <Input
              aria-label={t('pipelines.orchestration.repeatItems')}
              style={{ width: 220 }}
              placeholder={t('pipelines.orchestration.repeatItems')}
              value={repeat.items ?? ''}
              onChange={(event) =>
                patch({ repeat: { ...repeat, items: event.target.value || null } })
              }
            />
            <Input
              aria-label={t('pipelines.orchestration.expression')}
              style={{ width: 220 }}
              placeholder="${item.ready}"
              value={repeat.when ?? ''}
              onChange={(event) =>
                patch({ repeat: { ...repeat, when: event.target.value || null } })
              }
            />
            <Space.Compact>
              <Space.Addon>{t('pipelines.orchestration.repeatMaxIter')}</Space.Addon>
              <Input
                aria-label={t('pipelines.orchestration.repeatMaxIter')}
                type="number"
                style={{ width: 70 }}
                value={repeat.maxIterations}
                onChange={(event) =>
                  patch({
                    repeat: { ...repeat, maxIterations: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Space.Compact>
              <Space.Addon>{t('pipelines.orchestration.repeatMaxPar')}</Space.Addon>
              <Input
                aria-label={t('pipelines.orchestration.repeatMaxPar')}
                type="number"
                style={{ width: 70 }}
                value={repeat.maxParallel}
                onChange={(event) =>
                  patch({
                    repeat: { ...repeat, maxParallel: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Select
              aria-label={t('pipelines.orchestration.repeat')}
              style={{ minWidth: 150 }}
              popupMatchSelectWidth={false}
              value={repeat.failureMode}
              options={MATRIX_FAILURE_MODES.map((mode) => ({
                value: mode,
                label: t(`pipelines.matrixFailureMode.${mode}`),
              }))}
              onChange={(failureMode) =>
                patch({
                  repeat: {
                    ...repeat,
                    failureMode: failureMode as 'ALL' | 'QUORUM' | 'ANY',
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
