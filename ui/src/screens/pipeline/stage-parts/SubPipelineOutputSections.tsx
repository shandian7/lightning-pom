// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { Button, Collapse, Input, Select, Space, Switch, Typography } from 'antd';
import type { PipelineStageWrite } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import { JsonInput } from './common';
import type { PatchStage, References } from './types';

const SUB_MODES = ['SYNC', 'ASYNC'] as const;
const OUTPUT_TYPES = ['STRING', 'NUMBER', 'BOOLEAN', 'JSON', 'SECRET'] as const;

export function SubPipelineOutputSections(props: {
  stage: PipelineStageWrite;
  references: References;
  patch: PatchStage;
}) {
  const { stage, references, patch } = props;
  const subPipeline = stage.pipeline;
  const outputs = stage.outputs ?? [];
  return (
    <>
      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.subPipeline')}</Space.Addon>
          <Switch
            checked={subPipeline != null}
            onChange={(value) =>
              patch({ pipeline: value ? { definitionId: '', mode: 'SYNC' } : null })
            }
          />
        </Space.Compact>
        {subPipeline ? (
          <>
            {/* A sub-pipeline is one of this tenant's own definitions - picking it by name beats asking
                for its UUID, and selecting one pins the version to latest unless set explicitly. */}
            <Select
              aria-label={t('pipelines.orchestration.subPipelineId')}
              style={{ minWidth: 260 }}
              showSearch
              popupMatchSelectWidth={false}
              value={subPipeline.definitionId || undefined}
              placeholder={t('pipelines.orchestration.subPipelineId')}
              options={references.pipelines.map((pipeline) => ({
                value: pipeline.id,
                label: `${pipeline.name} · v${pipeline.definitionVersion}`,
              }))}
              onChange={(definitionId) =>
                patch({
                  pipeline: { ...subPipeline, definitionId: definitionId ?? '', version: null },
                })
              }
            />
            <Select
              aria-label={t('pipelines.orchestration.subPipeline')}
              style={{ minWidth: 130 }}
              popupMatchSelectWidth={false}
              value={subPipeline.mode}
              options={SUB_MODES.map((mode) => ({
                value: mode,
                label: t(`pipelines.subMode.${mode}`),
              }))}
              onChange={(mode) =>
                patch({ pipeline: { ...subPipeline, mode: mode as 'SYNC' | 'ASYNC' } })
              }
            />
            <Input
              aria-label={t('pipelines.orchestration.subPipelineVersion')}
              type="number"
              style={{ width: 90 }}
              placeholder={t('pipelines.orchestration.subPipelineVersion')}
              value={subPipeline.version ?? ''}
              onChange={(event) =>
                patch({
                  pipeline: {
                    ...subPipeline,
                    version: event.target.value ? Number(event.target.value) : null,
                  },
                })
              }
            />
            <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
              {t('pipelines.orchestration.subPipelineLatest')}
            </Typography.Text>
          </>
        ) : null}
      </Space>
      {subPipeline ? (
        <Collapse
          size="small"
          items={[
            {
              key: 'sub-pipeline-json',
              label: t('pipelines.orchestration.jsonDetails'),
              children: (
                <Space wrap>
                  <JsonInput
                    label={t('pipelines.orchestration.subParameters')}
                    value={subPipeline.parameters ?? {}}
                    onChange={(value) =>
                      patch({
                        pipeline: {
                          ...subPipeline,
                          parameters: (value ?? {}) as Record<string, string>,
                        },
                      })
                    }
                  />
                  <JsonInput
                    label={t('pipelines.orchestration.subOutputMapping')}
                    value={subPipeline.outputMapping ?? {}}
                    onChange={(value) =>
                      patch({
                        pipeline: {
                          ...subPipeline,
                          outputMapping: (value ?? {}) as Record<string, string>,
                        },
                      })
                    }
                  />
                  <JsonInput
                    label={t('pipelines.orchestration.subArtifactMapping')}
                    value={subPipeline.artifactMapping ?? {}}
                    onChange={(value) =>
                      patch({
                        pipeline: {
                          ...subPipeline,
                          artifactMapping: (value ?? {}) as Record<string, string>,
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

      <div>
        <Typography.Text strong>{t('pipelines.orchestration.outputs')}</Typography.Text>
        {outputs.map((output, outputIndex) => (
          <Space
            // biome-ignore lint/suspicious/noArrayIndexKey: output rows are unnamed while being typed, so position is the only stable identity.
            key={`${output.name}-${outputIndex}`}
            wrap
            style={{ marginTop: 'var(--lp-space-1)' }}
          >
            <Input
              aria-label={t('pipelines.orchestration.outputName')}
              style={{ width: 160 }}
              placeholder={t('pipelines.orchestration.outputName')}
              value={output.name}
              onChange={(event) =>
                patch({
                  outputs: outputs.map((row, i) =>
                    i === outputIndex ? { ...row, name: event.target.value } : row,
                  ),
                })
              }
            />
            <Select
              aria-label={t('pipelines.orchestration.outputs')}
              style={{ width: 130 }}
              popupMatchSelectWidth={false}
              value={output.type}
              options={OUTPUT_TYPES.map((type) => ({
                value: type,
                label: t(`pipelines.outputType.${type}`),
              }))}
              onChange={(type) =>
                patch({
                  outputs: outputs.map((row, i) =>
                    i === outputIndex
                      ? { ...row, type: type as (typeof OUTPUT_TYPES)[number] }
                      : row,
                  ),
                })
              }
            />
            <Input
              aria-label={t('pipelines.orchestration.outputFrom')}
              style={{ width: 220 }}
              placeholder="${upstream.outputs.result}"
              value={output.from}
              onChange={(event) =>
                patch({
                  outputs: outputs.map((row, i) =>
                    i === outputIndex ? { ...row, from: event.target.value } : row,
                  ),
                })
              }
            />
            <Space>
              {t('pipelines.orchestration.secretFlag')}
              <Switch
                aria-label={t('pipelines.orchestration.secretFlag')}
                checked={output.secret}
                onChange={(value) =>
                  patch({
                    outputs: outputs.map((row, i) =>
                      i === outputIndex ? { ...row, secret: value } : row,
                    ),
                  })
                }
              />
            </Space>
            <Button
              danger
              size="small"
              icon={<DeleteOutlined />}
              onClick={() => patch({ outputs: outputs.filter((_, i) => i !== outputIndex) })}
            />
          </Space>
        ))}
        <Button
          size="small"
          icon={<PlusOutlined />}
          style={{ marginTop: 'var(--lp-space-1)' }}
          onClick={() =>
            patch({
              outputs: [
                ...outputs,
                { name: '', type: 'STRING', from: '', secret: false, collect: 'LIST' },
              ],
            })
          }
        >
          {t('pipelines.orchestration.addOutput')}
        </Button>
      </div>
    </>
  );
}
