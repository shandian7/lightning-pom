import { ReloadOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Descriptions,
  Input,
  InputNumber,
  Modal,
  Popconfirm,
  Select,
  Space,
  Switch,
  Tag,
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
import { useReadFailure } from '../../hooks/useReadFailure';

const TIMEZONES = [
  'UTC',
  'Asia/Shanghai',
  'Asia/Hong_Kong',
  'Asia/Tokyo',
  'Asia/Singapore',
  'Europe/London',
  'Europe/Berlin',
  'America/New_York',
  'America/Los_Angeles',
];

const CRON_PRESETS = [
  { key: 'hourly', expression: '0 * * * *' },
  { key: 'daily', expression: '0 0 * * *' },
  { key: 'weekly', expression: '0 0 * * 1' },
] as const;

/** Five whitespace-separated fields, none empty - the shape every cron entry point accepts. It is a shape
 *  check, not a full calendar parse: it catches the two mistakes that actually happen (a four-field
 * expression or a trailing space artifact) without pretending to validate ranges. */
function cronLooksValid(expression: string): boolean {
  const parts = expression.trim().split(/\s+/);
  return parts.length === 5 && parts.every((part) => part.length > 0);
}

export function PipelineTriggers(props: { definitionId: string; report: Reporter }) {
  const onReadFailure = props.report('pipeline-triggers-read');
  const onWriteFailure = props.report('pipeline-triggers-write');
  const [readFailure, setReadFailure] = useReadFailure();
  const [triggers, setTriggers] = useState<PipelineTriggerView[]>([]);
  const [cronExpression, setCronExpression] = useState('*/5 * * * *');
  const [timezone, setTimezone] = useState(
    () => Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC',
  );
  const [cronEnabled, setCronEnabled] = useState(true);
  const [cronInterval, setCronInterval] = useState(0);
  const [hookEnabled, setHookEnabled] = useState(true);
  const [hookInterval, setHookInterval] = useState(0);
  const [secret, setSecret] = useState<string | null>(null);
  const [secretCopied, setSecretCopied] = useState(false);
  const [cronError, setCronError] = useState<string | null>(null);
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
  }, [props.definitionId, onReadFailure, setReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const run = async (work: () => Promise<PipelineTriggerConfiguration | true | Failure>) => {
    setBusy(true);
    const answer = await work();
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    if (typeof answer === 'object' && answer.secret) {
      setSecret(answer.secret);
      setSecretCopied(false);
    }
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
          <Card size="small" title={t('pipelines.triggers.cron')}>
            <Space orientation="vertical" style={{ width: '100%' }}>
              <Space wrap align="end">
                <label htmlFor="cron-expression">
                  {t('pipelines.triggers.expression')}
                  <Input
                    id="cron-expression"
                    value={cronExpression}
                    status={cronError ? 'error' : undefined}
                    onChange={(event) => {
                      setCronExpression(event.target.value);
                      setCronError(null);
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
                    value={timezone || undefined}
                    placeholder="UTC"
                    options={TIMEZONES.map((zone) => ({ value: zone, label: zone }))}
                    onChange={(value) => setTimezone(value ?? '')}
                    style={{ minWidth: 180 }}
                  />
                </label>
                <label htmlFor="cron-interval">
                  {t('pipelines.triggers.interval')}
                  <InputNumber
                    id="cron-interval"
                    aria-label={t('pipelines.triggers.interval')}
                    min={0}
                    value={cronInterval}
                    onChange={(value) => setCronInterval(value ?? 0)}
                  />
                </label>
                <Space>
                  <span>{t('pipelines.enabled')}</span>
                  <Switch checked={cronEnabled} onChange={setCronEnabled} />
                </Space>
                <Button
                  type="primary"
                  loading={busy}
                  onClick={() => {
                    if (!cronLooksValid(cronExpression)) {
                      setCronError(t('pipelines.cron.invalid'));
                      return;
                    }
                    setCronError(null);
                    void run(() =>
                      savePipelineCron(props.definitionId, {
                        cronExpression,
                        timezone,
                        enabled: cronEnabled,
                        minIntervalSeconds: cronInterval,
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
                    onConfirm={() => void run(() => deletePipelineCron(props.definitionId))}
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
                      setCronExpression(preset.expression);
                      setCronError(null);
                    }}
                  >
                    {t(`pipelines.cron.preset.${preset.key}`)}
                  </Button>
                ))}
                {cronError ? <Alert type="error" title={cronError} /> : null}
              </Space>
            </Space>
          </Card>
          <Card size="small" title={t('pipelines.triggers.hook')}>
            <Space wrap align="end">
              <label htmlFor="hook-interval">
                {t('pipelines.triggers.interval')}
                <InputNumber
                  id="hook-interval"
                  aria-label={t('pipelines.triggers.interval')}
                  min={0}
                  value={hookInterval}
                  onChange={(value) => setHookInterval(value ?? 0)}
                />
              </label>
              <Space>
                <span>{t('pipelines.enabled')}</span>
                <Switch checked={hookEnabled} onChange={setHookEnabled} />
              </Space>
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
                  <Popconfirm
                    title={t('pipelines.triggers.rotateConfirm')}
                    okText={t('pipelines.triggers.rotate')}
                    cancelText={t('common.rethink')}
                    okButtonProps={{ danger: true }}
                    onConfirm={() => void run(() => rotatePipelineHookSecret(props.definitionId))}
                  >
                    <Button loading={busy}>{t('pipelines.triggers.rotate')}</Button>
                  </Popconfirm>
                  <Popconfirm
                    title={t('pipelines.deleteNamedConfirm', {
                      name: t('pipelines.triggers.hook'),
                    })}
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
        footer={
          <Space>
            <Button
              disabled={secret == null}
              onClick={() => {
                if (secret == null) return;
                void navigator.clipboard?.writeText(secret).then(() => setSecretCopied(true));
              }}
            >
              {secretCopied ? t('common.copied') : t('pipelines.secret.copy')}
            </Button>
            <Button onClick={() => setSecret(null)}>{t('common.close')}</Button>
          </Space>
        }
        onCancel={() => setSecret(null)}
      >
        <Alert
          type="warning"
          title={t('pipelines.triggers.secretWarning')}
          style={{ marginBottom: 'var(--lp-space-3)' }}
        />
        <Input.TextArea
          value={secret ?? ''}
          readOnly
          autoSize={{ minRows: 3, maxRows: 5 }}
          aria-label={t('pipelines.triggers.secret')}
        />
        <Typography.Text type="secondary">{t('pipelines.triggers.signature')}</Typography.Text>
      </Modal>
    </Card>
  );
}
