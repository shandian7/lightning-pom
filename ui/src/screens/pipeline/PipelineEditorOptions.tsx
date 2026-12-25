// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  Alert,
  Button,
  Card,
  Descriptions,
  Input,
  InputNumber,
  Select,
  Space,
  Switch,
  Tag,
} from 'antd';
import { t } from '../../i18n/i18n';
import { failurePolicyKey, onLimitKey } from './i18n/labels';
import type { PipelineEditorState } from './usePipelineEditor';

/** Dry-run simulation answer and the format-v2 options card of the pipeline editor modal. */
export function PipelineEditorOptions(props: { state: PipelineEditorState }) {
  const {
    simulation,
    setSimulation,
    formatVersion,
    draft,
    patchDraft,
    parametersText,
    setParametersText,
    concurrencyEnabled,
    setConcurrencyEnabled,
    patchConcurrency,
  } = props.state;
  return (
    <>
      {simulation ? (
        <Card
          size="small"
          title={
            <>
              <Tag color="blue">{t('pipelines.orchestration.dryRunBadge')}</Tag>
              {t('pipelines.orchestration.simulation')}
            </>
          }
          extra={
            <Button size="small" onClick={() => setSimulation(null)}>
              {t('common.close')}
            </Button>
          }
        >
          <Space orientation="vertical" size={8} style={{ width: '100%' }}>
            <Space wrap>
              <Tag>
                {t('pipelines.orchestration.matrixInstances')}: {simulation.matrixInstances}
              </Tag>
              <Tag>
                {t('pipelines.orchestration.loopInstances')}: {simulation.loopInstances}
              </Tag>
              <Tag>
                {t('pipelines.orchestration.concurrencyPeak')}: {simulation.expectedConcurrencyPeak}
              </Tag>
            </Space>
            <Descriptions
              column={1}
              size="small"
              items={[
                {
                  key: 'order',
                  label: t('pipelines.orchestration.topologicalOrder'),
                  children: simulation.topologicalOrder.join(' → ') || '—',
                },
                {
                  key: 'critical',
                  label: t('pipelines.graph.criticalPath'),
                  children: simulation.criticalPath.join(' → ') || '—',
                },
                {
                  key: 'conditions',
                  label: t('pipelines.orchestration.conditionResults'),
                  children:
                    Object.entries(simulation.conditionResults)
                      .map(([key, value]) => `${key}=${value}`)
                      .join(', ') || '—',
                },
                {
                  key: 'joins',
                  label: t('pipelines.orchestration.joinResults'),
                  children:
                    Object.entries(simulation.joinResults)
                      .map(([key, value]) => `${key}=${value}`)
                      .join(', ') || '—',
                },
              ]}
            />
            {simulation.warnings.length ? (
              <Alert type="warning" showIcon title={simulation.warnings.join('; ')} />
            ) : null}
            {simulation.errors.length ? (
              <Alert type="error" showIcon title={simulation.errors.join('; ')} />
            ) : null}
          </Space>
        </Card>
      ) : null}
      {formatVersion === 2 ? (
        <Card size="small" title={t('pipelines.options.title')}>
          <Space orientation="vertical" size={12} style={{ width: '100%' }}>
            <Space wrap size={24}>
              <label htmlFor="pipeline-max-stages">
                {t('pipelines.options.maxParallelStages')}
                <InputNumber
                  id="pipeline-max-stages"
                  min={1}
                  max={64}
                  value={draft.maxParallelStages}
                  onChange={(value) => patchDraft({ maxParallelStages: value ?? 1 })}
                />
              </label>
              <label htmlFor="pipeline-max-instances">
                {t('pipelines.options.maxParallelInstances')}
                <InputNumber
                  id="pipeline-max-instances"
                  min={1}
                  max={1000}
                  value={draft.maxParallelInstances}
                  onChange={(value) => patchDraft({ maxParallelInstances: value ?? 1 })}
                />
              </label>
              <label htmlFor="pipeline-failure-policy">
                {t('pipelines.options.defaultFailurePolicy')}
                <Select
                  id="pipeline-failure-policy"
                  value={draft.defaultFailurePolicy}
                  onChange={(value) => patchDraft({ defaultFailurePolicy: value })}
                  options={[
                    { value: 'STOP_PIPELINE', label: t(failurePolicyKey('STOP_PIPELINE')) },
                    { value: 'STOP_BRANCH', label: t(failurePolicyKey('STOP_BRANCH')) },
                    { value: 'CONTINUE', label: t(failurePolicyKey('CONTINUE')) },
                  ]}
                  style={{ minWidth: 180 }}
                />
              </label>
              <label htmlFor="pipeline-run-timeout">
                {t('pipelines.options.runTimeoutSeconds')}
                <InputNumber
                  id="pipeline-run-timeout"
                  min={1}
                  max={86400}
                  value={draft.runTimeoutSeconds}
                  onChange={(value) => patchDraft({ runTimeoutSeconds: value ?? 86400 })}
                />
              </label>
            </Space>
            <Space wrap size={24} align="center">
              <Space>
                <Switch checked={concurrencyEnabled} onChange={setConcurrencyEnabled} />
                {t('pipelines.options.concurrency')}
              </Space>
              {concurrencyEnabled ? (
                <>
                  <label htmlFor="pipeline-concurrency-key">
                    {t('pipelines.options.concurrencyKey')}
                    <Input
                      id="pipeline-concurrency-key"
                      value={draft.concurrency?.key ?? ''}
                      placeholder={t('pipelines.options.concurrencyKeyHint')}
                      onChange={(event) => patchConcurrency({ key: event.target.value })}
                    />
                  </label>
                  <label htmlFor="pipeline-concurrency-runs">
                    {t('pipelines.options.maxActiveRuns')}
                    <InputNumber
                      id="pipeline-concurrency-runs"
                      min={1}
                      max={100}
                      value={draft.concurrency?.maxActiveRuns ?? 1}
                      onChange={(value) => patchConcurrency({ maxActiveRuns: value ?? 1 })}
                    />
                  </label>
                  <label htmlFor="pipeline-concurrency-limit">
                    {t('pipelines.options.onLimit')}
                    <Select
                      id="pipeline-concurrency-limit"
                      value={draft.concurrency?.onLimit ?? 'QUEUE'}
                      onChange={(value) => patchConcurrency({ onLimit: value })}
                      options={[
                        { value: 'QUEUE', label: t(onLimitKey('QUEUE')) },
                        { value: 'SKIP', label: t(onLimitKey('SKIP')) },
                        { value: 'FAIL', label: t(onLimitKey('FAIL')) },
                      ]}
                      style={{ minWidth: 140 }}
                    />
                  </label>
                  <label htmlFor="pipeline-concurrency-ttl">
                    {t('pipelines.options.queueTtlSeconds')}
                    <InputNumber
                      id="pipeline-concurrency-ttl"
                      min={60}
                      max={86400}
                      value={draft.concurrency?.queueTtlSeconds ?? 3600}
                      onChange={(value) => patchConcurrency({ queueTtlSeconds: value ?? 3600 })}
                    />
                  </label>
                  <label htmlFor="pipeline-concurrency-priority">
                    {t('pipelines.options.priority')}
                    <InputNumber
                      id="pipeline-concurrency-priority"
                      min={0}
                      max={9}
                      value={draft.concurrency?.priority ?? 5}
                      onChange={(value) => patchConcurrency({ priority: value ?? 5 })}
                    />
                  </label>
                </>
              ) : null}
            </Space>
            <label htmlFor="pipeline-parameters">
              {t('pipelines.options.parameters')}
              <Input.TextArea
                id="pipeline-parameters"
                value={parametersText}
                onChange={(event) => setParametersText(event.target.value)}
                autoSize={{ minRows: 4, maxRows: 12 }}
                spellCheck={false}
              />
            </label>
          </Space>
        </Card>
      ) : null}
    </>
  );
}
