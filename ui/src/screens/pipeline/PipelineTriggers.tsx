import { ReloadOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Descriptions,
  Input,
  Modal,
  Popconfirm,
  Space,
  Switch,
  Typography,
} from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  deletePipelineCron,
  deletePipelineHook,
  isFailure,
  listPipelineTriggers,
  rotatePipelineHookSecret,
  savePipelineCron,
  savePipelineHook,
  type Failure,
  type PipelineTriggerConfiguration,
  type PipelineTriggerView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

export function PipelineTriggers(props: { definitionId: string; report: Reporter }) {
  const onReadFailure = props.report('pipeline-triggers-read');
  const onWriteFailure = props.report('pipeline-triggers-write');
  const [readFailure, setReadFailure] = useState<Failure | null>(null);
  const [triggers, setTriggers] = useState<PipelineTriggerView[]>([]);
  const [cronExpression, setCronExpression] = useState('*/5 * * * *');
  const [timezone, setTimezone] = useState('UTC');
  const [cronEnabled, setCronEnabled] = useState(true);
  const [cronInterval, setCronInterval] = useState(0);
  const [hookEnabled, setHookEnabled] = useState(true);
  const [hookInterval, setHookInterval] = useState(0);
  const [secret, setSecret] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const reload = useCallback(async () => {
    const answer = await listPipelineTriggers(props.definitionId);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailure(escalatedFailure([answer]));
      return;
    }
    setReadFailure(null);
    setTriggers(answer);
    const cron = answer.find((trigger) => trigger.kind === 'CRON');
    const hook = answer.find((trigger) => trigger.kind === 'HOOK');
    if (cron) {
      setCronExpression(cron.cronExpression ?? '');
      setTimezone(cron.timezone ?? 'UTC');
      setCronEnabled(cron.enabled);
      setCronInterval(cron.minIntervalSeconds);
    }
    if (hook) {
      setHookEnabled(hook.enabled);
      setHookInterval(hook.minIntervalSeconds);
    }
    onReadFailure(null);
  }, [props.definitionId, onReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const run = async (work: () => Promise<PipelineTriggerConfiguration | true | Failure>) => {
    setBusy(true);
    const answer = await work();
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    if (typeof answer === 'object' && answer.secret) setSecret(answer.secret);
    await reload();
  };

  const cron = triggers.find((trigger) => trigger.kind === 'CRON');
  const hook = triggers.find((trigger) => trigger.kind === 'HOOK');

  return (
    <Card
      title={t('pipelines.triggers.title')}
      extra={<Button icon={<ReloadOutlined />} loading={busy} onClick={() => void reload()} />}
    >
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <InlineFailures failures={[readFailure]} onRetry={() => void reload()} />
        <Can action="READ_PIPELINE_DETAILS">
          <Descriptions
            column={2}
            items={[
              {
                key: 'cron',
                label: t('pipelines.triggers.cron'),
                children: cron
                  ? `${cron.cronExpression} · ${cron.timezone} · ${cron.enabled ? 'ON' : 'OFF'}`
                  : t('pipelines.triggers.none'),
              },
              {
                key: 'hook',
                label: t('pipelines.triggers.hook'),
                children: hook
                  ? `/api/v1/pipeline-hooks/${hook.id} · ${hook.enabled ? 'ON' : 'OFF'}`
                  : t('pipelines.triggers.none'),
              },
            ]}
          />
        </Can>
        <Can action="MANAGE_PIPELINE_TRIGGERS">
          <Card size="small" title={t('pipelines.triggers.cron')}>
            <Space wrap align="end">
              <Input
                value={cronExpression}
                onChange={(event) => setCronExpression(event.target.value)}
                placeholder="*/5 * * * *"
                aria-label={t('pipelines.triggers.expression')}
              />
              <Input
                value={timezone}
                onChange={(event) => setTimezone(event.target.value)}
                aria-label={t('pipelines.triggers.timezone')}
              />
              <Input
                type="number"
                min={0}
                value={cronInterval}
                onChange={(event) => setCronInterval(Number(event.target.value))}
                aria-label={t('pipelines.triggers.interval')}
              />
              <span>{t('pipelines.enabled')}</span>
              <Switch checked={cronEnabled} onChange={setCronEnabled} />
              <Button
                type="primary"
                loading={busy}
                onClick={() =>
                  void run(() =>
                    savePipelineCron(props.definitionId, {
                      cronExpression,
                      timezone,
                      enabled: cronEnabled,
                      minIntervalSeconds: cronInterval,
                    }),
                  )
                }
              >
                {t('common.save')}
              </Button>
              {cron ? (
                <Popconfirm
                  title={`${t('pipelines.delete')}?`}
                  onConfirm={() => void run(() => deletePipelineCron(props.definitionId))}
                >
                  <Button danger>{t('pipelines.delete')}</Button>
                </Popconfirm>
              ) : null}
            </Space>
          </Card>
          <Card size="small" title={t('pipelines.triggers.hook')}>
            <Space wrap align="end">
              <Input
                type="number"
                min={0}
                value={hookInterval}
                onChange={(event) => setHookInterval(Number(event.target.value))}
                aria-label={t('pipelines.triggers.interval')}
              />
              <span>{t('pipelines.enabled')}</span>
              <Switch checked={hookEnabled} onChange={setHookEnabled} />
              <Button
                type="primary"
                loading={busy}
                onClick={() =>
                  void run(() =>
                    savePipelineHook(props.definitionId, {
                      enabled: hookEnabled,
                      minIntervalSeconds: hookInterval,
                    }),
                  )
                }
              >
                {hook ? t('common.save') : t('pipelines.triggers.createHook')}
              </Button>
              {hook ? (
                <>
                  <Button
                    loading={busy}
                    onClick={() => void run(() => rotatePipelineHookSecret(props.definitionId))}
                  >
                    {t('pipelines.triggers.rotate')}
                  </Button>
                  <Popconfirm
                    title={`${t('pipelines.delete')}?`}
                    onConfirm={() => void run(() => deletePipelineHook(props.definitionId))}
                  >
                    <Button danger>{t('pipelines.delete')}</Button>
                  </Popconfirm>
                </>
              ) : null}
            </Space>
          </Card>
        </Can>
      </Space>
      <Modal
        title={t('pipelines.triggers.secret')}
        open={secret != null}
        footer={<Button onClick={() => setSecret(null)}>{t('common.close')}</Button>}
        onCancel={() => setSecret(null)}
      >
        <Alert
          type="warning"
          title={t('pipelines.triggers.secretWarning')}
          style={{ marginBottom: 'var(--lp-space-3)' }}
        />
        <Input.TextArea value={secret ?? ''} readOnly autoSize={{ minRows: 3, maxRows: 5 }} />
        <Typography.Text type="secondary">{t('pipelines.triggers.signature')}</Typography.Text>
      </Modal>
    </Card>
  );
}
