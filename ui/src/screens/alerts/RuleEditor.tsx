import { Form, Input, InputNumber, Select, Space, Switch } from 'antd';
import { useCallback, useState } from 'react';
import { createAlertRule, isFailure, unreachableFailure, updateAlertRule } from '../../api/api';
import type { AlertChannelView, AlertRuleView } from '../../api/api';
import { useReporter } from '../../components/FailureReporter';
import { useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { MemberSelect } from '../../components/selectors/domainSelectors';
import { t } from '../../i18n/i18n';
import { EditorDrawer } from './EditorDrawer';
import { useEditorDraft } from './useEditorDraft';

const RULE_TYPES = [
  'AGENT_STALE',
  'TRANSFER_STALLED',
  'TRANSFER_FAILED',
  'BUILD_FAILED',
  'RELEASE_FAILED_OR_PARTIAL',
  'AGENT_RESOURCE',
  'SERVICE_FAILED',
  'SERVICE_UNHEALTHY',
] as const;

const SEVERITIES = ['INFO', 'WARNING', 'CRITICAL'] as const;

type RuleValues = {
  name: string;
  type: string;
  severity: string;
  enabled: boolean;
  repeatMinutes: number;
  resolveAfterClean: number;
  notifyOnResolve: boolean;
  staleMinutes?: number;
  stalledMinutes?: number;
  windowMinutes?: number;
  failures?: number;
  cpuPercent?: number;
  memoryPercent?: number;
  diskPercent?: number;
  load1?: number;
  ownerUserIds: string[];
  channelIds: string[];
};

function defaultValues(): RuleValues {
  return {
    name: '',
    type: 'AGENT_STALE',
    severity: 'WARNING',
    enabled: true,
    repeatMinutes: 60,
    resolveAfterClean: 2,
    notifyOnResolve: true,
    staleMinutes: 15,
    stalledMinutes: 30,
    windowMinutes: 60,
    failures: 1,
    cpuPercent: 80,
    memoryPercent: 85,
    diskPercent: 90,
    load1: 4,
    ownerUserIds: [],
    channelIds: [],
  };
}

function storedValues(rule: AlertRuleView): RuleValues {
  return {
    ...defaultValues(),
    name: rule.name,
    type: rule.type,
    severity: rule.severity,
    enabled: rule.enabled,
    repeatMinutes: rule.repeatMinutes,
    resolveAfterClean: rule.resolveAfterClean,
    notifyOnResolve: rule.notifyOnResolve,
    staleMinutes: rule.params.staleMinutes,
    stalledMinutes: rule.params.stalledMinutes,
    windowMinutes: rule.params.windowMinutes,
    failures: rule.params.failures,
    cpuPercent: rule.params.cpuPercent,
    memoryPercent: rule.params.memoryPercent,
    diskPercent: rule.params.diskPercent,
    load1: rule.params.load1,
    ownerUserIds: rule.ownerUserIds,
    channelIds: rule.channelIds,
  };
}

/**
 * Only fields the current rule type can submit count; hidden defaults must not make an edit dirty.
 * The explicit order matters: antd registers watched keys in field-mount order, while the stored object
 * has another order, so comparing raw JSON would call every untouched edit dirty.
 */
function submittedValues(values: Partial<RuleValues> | undefined): Partial<RuleValues> {
  const type = values?.type;
  const common: Partial<RuleValues> = {
    name: values?.name,
    type,
    severity: values?.severity,
    enabled: values?.enabled,
    repeatMinutes: values?.repeatMinutes,
    resolveAfterClean: values?.resolveAfterClean,
    notifyOnResolve: values?.notifyOnResolve,
    ownerUserIds: values?.ownerUserIds,
    channelIds: values?.channelIds,
  };
  if (type === 'AGENT_STALE') return { ...common, staleMinutes: values?.staleMinutes };
  if (type === 'TRANSFER_STALLED') return { ...common, stalledMinutes: values?.stalledMinutes };
  if (type === 'BUILD_FAILED') {
    return {
      ...common,
      windowMinutes: values?.windowMinutes,
      failures: values?.failures,
    };
  }
  if (type === 'AGENT_RESOURCE') {
    return {
      ...common,
      cpuPercent: values?.cpuPercent,
      memoryPercent: values?.memoryPercent,
      diskPercent: values?.diskPercent,
      load1: values?.load1,
    };
  }
  if (type === 'TRANSFER_FAILED' || type === 'RELEASE_FAILED_OR_PARTIAL') {
    return { ...common, windowMinutes: values?.windowMinutes };
  }
  return common;
}

export function RuleEditor(props: {
  open: boolean;
  editing: AlertRuleView | null;
  channels: AlertChannelView[];
  onClose: () => void;
  onSaved: () => void;
}) {
  const writeFailure = useLocalWriteFailure(useReporter(), 'alerts.rule');
  const [form] = Form.useForm<RuleValues>();
  const [busy, setBusy] = useState(false);
  const { draft, setDraft, requestClose } = useEditorDraft<RuleValues>({
    form,
    open: props.open,
    editing: props.editing,
    buildInitial: () => (props.editing === null ? defaultValues() : storedValues(props.editing)),
    submitted: submittedValues,
    clearFailure: writeFailure.clear,
    onClose: props.onClose,
  });
  const type = draft?.type;

  const submit = useCallback(async () => {
    const values = await form.validateFields().catch(() => null);
    if (values === null) {
      return;
    }
    const params =
      values.type === 'AGENT_STALE'
        ? { staleMinutes: values.staleMinutes }
        : values.type === 'TRANSFER_STALLED'
          ? { stalledMinutes: values.stalledMinutes }
          : values.type === 'BUILD_FAILED'
            ? { windowMinutes: values.windowMinutes, failures: values.failures }
            : values.type === 'AGENT_RESOURCE'
              ? {
                  cpuPercent: values.cpuPercent,
                  memoryPercent: values.memoryPercent,
                  diskPercent: values.diskPercent,
                  load1: values.load1,
                }
              : values.type === 'SERVICE_FAILED' || values.type === 'SERVICE_UNHEALTHY'
                ? {}
                : { windowMinutes: values.windowMinutes };
    const body = {
      name: values.name,
      type: values.type,
      severity: values.severity,
      enabled: values.enabled,
      params,
      repeatMinutes: values.repeatMinutes,
      resolveAfterClean: values.resolveAfterClean,
      notifyOnResolve: values.notifyOnResolve,
      ownerUserIds: values.ownerUserIds ?? [],
      channelIds: values.channelIds,
    };
    setBusy(true);
    try {
      const answer =
        props.editing === null
          ? await createAlertRule(body)
          : await updateAlertRule(props.editing.id, body);
      if (isFailure(answer)) {
        writeFailure.note(answer);
        return;
      }
      writeFailure.note(null);
      props.onSaved();
    } catch (cause) {
      writeFailure.note(unreachableFailure(cause));
    } finally {
      setBusy(false);
    }
  }, [form, props, writeFailure.note]);

  return (
    <EditorDrawer
      title={props.editing === null ? t('alerts.action.create') : t('alerts.action.edit')}
      open={props.open}
      busy={busy}
      onClose={requestClose}
      onSubmit={() => void submit()}
      failure={writeFailure.failure}
      onClear={writeFailure.clear}
    >
      <Form
        form={form}
        layout="vertical"
        disabled={busy}
        onValuesChange={(_, values) => setDraft(values)}
      >
        <Form.Item name="name" label={t('alerts.column.name')} rules={[{ required: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="type" label={t('alerts.column.type')}>
          <Select options={RULE_TYPES.map((value) => ({ value, label: value }))} />
        </Form.Item>
        <Form.Item name="severity" label={t('alerts.column.severity')}>
          <Select options={SEVERITIES.map((value) => ({ value, label: value }))} />
        </Form.Item>
        {type === 'AGENT_STALE' ? (
          <Form.Item name="staleMinutes" label={t('alerts.field.staleMinutes')}>
            <InputNumber min={1} max={1440} style={{ width: '100%' }} />
          </Form.Item>
        ) : null}
        {type === 'TRANSFER_STALLED' ? (
          <Form.Item name="stalledMinutes" label={t('alerts.field.stalledMinutes')}>
            <InputNumber min={1} max={1440} style={{ width: '100%' }} />
          </Form.Item>
        ) : null}
        {type === 'TRANSFER_FAILED' ||
        type === 'BUILD_FAILED' ||
        type === 'RELEASE_FAILED_OR_PARTIAL' ? (
          <Form.Item name="windowMinutes" label={t('alerts.field.windowMinutes')}>
            <InputNumber min={1} max={1440} style={{ width: '100%' }} />
          </Form.Item>
        ) : null}
        {type === 'BUILD_FAILED' ? (
          <Form.Item name="failures" label={t('alerts.field.failures')}>
            <InputNumber min={1} max={100} style={{ width: '100%' }} />
          </Form.Item>
        ) : null}
        {type === 'AGENT_RESOURCE' ? (
          <>
            <Form.Item name="cpuPercent" label={t('alerts.field.cpuPercent')}>
              <InputNumber min={0} max={100} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="memoryPercent" label={t('alerts.field.memoryPercent')}>
              <InputNumber min={0} max={100} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="diskPercent" label={t('alerts.field.diskPercent')}>
              <InputNumber min={0} max={100} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="load1" label={t('alerts.field.load1')}>
              <InputNumber min={0} max={1000} style={{ width: '100%' }} />
            </Form.Item>
          </>
        ) : null}
        <Space size={12} style={{ display: 'flex' }}>
          <Form.Item
            name="repeatMinutes"
            label={t('alerts.field.repeatMinutes')}
            style={{ flex: 1 }}
          >
            <InputNumber min={5} max={1440} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item
            name="resolveAfterClean"
            label={t('alerts.field.resolveAfterClean')}
            style={{ flex: 1 }}
          >
            <InputNumber min={1} max={10} style={{ width: '100%' }} />
          </Form.Item>
        </Space>
        <Space size={24}>
          <Form.Item name="enabled" label={t('alerts.column.enabled')} valuePropName="checked">
            <Switch />
          </Form.Item>
          <Form.Item
            name="notifyOnResolve"
            label={t('alerts.field.notifyOnResolve')}
            valuePropName="checked"
          >
            <Switch />
          </Form.Item>
        </Space>
        <Form.Item
          name="ownerUserIds"
          label={t('alerts.field.owners')}
          rules={[{ required: true }]}
        >
          <MemberSelect
            mode="multiple"
            ariaLabel={t('alerts.field.owners')}
            placeholder={t('alerts.field.ownersHint')}
          />
        </Form.Item>
        <Form.Item
          name="channelIds"
          label={t('alerts.field.channels')}
          rules={[{ required: true }]}
        >
          <Select
            mode="multiple"
            options={props.channels.map((channel) => ({ value: channel.id, label: channel.name }))}
          />
        </Form.Item>
      </Form>
    </EditorDrawer>
  );
}
