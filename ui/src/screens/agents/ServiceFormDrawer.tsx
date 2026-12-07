import type { ServiceProbeKind, ServiceRestartPolicy, ServiceRunMode } from '../../api/api';
import { Alert, Button, Drawer, Form, Input, InputNumber, Select, Space, Switch } from 'antd';
import { useEffect, useMemo, useState } from 'react';
import type { ConstantServiceView, Failure } from '../../api/api';
import { LocalWriteFailure } from '../../components/LocalWriteFailure';
import { ScriptSelect } from '../../components/selectors/domainSelectors';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';

export function ServiceFormDrawer(props: {
  open: boolean;
  service: ConstantServiceView | null;
  onClose: () => void;
  onSave: (values: ServiceFormValues) => Promise<boolean>;
  writeFailure?: Failure | null;
  onClearFailure?: () => void;
}) {
  const [form] = Form.useForm<ServiceFormValues>();
  const draft = Form.useWatch([], form) as Partial<ServiceFormValues> | undefined;
  const mode = Form.useWatch('runMode', form);
  const probeKind = Form.useWatch('probeKind', form);
  const [saving, setSaving] = useState(false);
  const initial = useMemo(() => initialValues(props.service), [props.service]);
  const dirty = props.open && draft !== undefined && !sameDraft(draft, initial);
  const requestClose = useDirtyClose(dirty, props.onClose);

  useEffect(() => {
    if (props.open) {
      form.setFieldsValue(initial);
    } else {
      form.resetFields();
    }
  }, [form, initial, props.open]);

  return (
    <Drawer
      open={props.open}
      title={props.service === null ? t('services.new') : t('services.edit')}
      size={520}
      onClose={requestClose}
      extra={
        <Space size={8}>
          <Button onClick={requestClose}>{t('common.cancel')}</Button>
          <Button
            type="primary"
            loading={saving}
            onClick={async () => {
              const values = await form.validateFields().catch(() => null);
              if (values === null) {
                return;
              }
              setSaving(true);
              const ok = await props.onSave(values);
              setSaving(false);
              if (ok) {
                props.onClose();
              }
            }}
          >
            {t('common.save')}
          </Button>
        </Space>
      }
    >
      <LocalWriteFailure
        failure={props.writeFailure ?? null}
        onClose={props.onClearFailure ?? (() => {})}
      />
      {props.service?.hasEnvironment ? (
        <Alert
          type="warning"
          showIcon
          title={t('services.envEditBlocked')}
          style={{ marginBottom: 'var(--lp-space-3)' }}
        />
      ) : null}
      <Form form={form} layout="vertical">
        <Form.Item name="name" label={t('services.name')} rules={[{ required: true }]}>
          <Input maxLength={128} />
        </Form.Item>
        <Form.Item name="runMode" label={t('services.mode')} rules={[{ required: true }]}>
          <Select
            options={[
              { value: 'JAR', label: 'JAR' },
              { value: 'FILE', label: 'FILE' },
              { value: 'SCRIPT', label: 'SCRIPT' },
            ]}
          />
        </Form.Item>
        <Form.Item
          name="workingDirectory"
          label={t('services.workingDirectory')}
          rules={[{ required: true }]}
        >
          <Input maxLength={512} placeholder="/opt/app" />
        </Form.Item>
        {mode === 'JAR' ? (
          <>
            <Form.Item
              name="mainClass"
              label={t('services.mainClass')}
              rules={[{ required: true }]}
            >
              <Input maxLength={255} />
            </Form.Item>
            <Form.Item name="jvmArgs" label={t('services.jvmArgs')}>
              <Input />
            </Form.Item>
            <Form.Item name="args" label={t('services.args')}>
              <Input />
            </Form.Item>
          </>
        ) : null}
        {mode === 'FILE' || mode === 'SCRIPT' ? (
          <Form.Item name="command" label={t('services.command')} rules={[{ required: true }]}>
            <Input.TextArea rows={3} maxLength={65_536} />
          </Form.Item>
        ) : null}
        {mode === 'SCRIPT' ? (
          <Form.Item name="scriptId" label={t('services.scriptId')} rules={[{ required: true }]}>
            <ScriptSelect ariaLabel={t('services.scriptId')} placeholder={t('services.scriptId')} />
          </Form.Item>
        ) : null}
        <Form.Item name="restartPolicy" label={t('services.restartPolicy')}>
          <Select
            options={[
              { value: 'ON_FAILURE', label: 'ON_FAILURE' },
              { value: 'ALWAYS', label: 'ALWAYS' },
              { value: 'NEVER', label: 'NEVER' },
            ]}
          />
        </Form.Item>
        <Form.Item name="autoStart" label={t('services.autoStart')} valuePropName="checked">
          <Switch />
        </Form.Item>
        <Form.Item name="logMaxBytes" label={t('services.logMaxBytes')}>
          <InputNumber min={1024} max={1024 * 1024 * 1024} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="logKeepFiles" label={t('services.logKeepFiles')}>
          <InputNumber min={1} max={50} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="probeKind" label={t('services.probeKind')}>
          <Select
            options={[
              { value: 'NONE', label: t('services.probeNone') },
              { value: 'TCP', label: 'TCP' },
              { value: 'HTTP', label: 'HTTP' },
            ]}
          />
        </Form.Item>
        {probeKind !== 'NONE' ? (
          <>
            <Form.Item
              name="probePort"
              label={t('services.probePort')}
              rules={[{ required: true }]}
            >
              <InputNumber min={1} max={65_535} style={{ width: '100%' }} />
            </Form.Item>
            {probeKind === 'HTTP' ? (
              <Form.Item
                name="probePath"
                label={t('services.probePath')}
                rules={[{ required: true, pattern: /^\// }]}
              >
                <Input maxLength={256} placeholder="/health" />
              </Form.Item>
            ) : null}
            <Form.Item
              name="probeIntervalSeconds"
              label={t('services.probeInterval')}
              rules={[{ required: true }]}
            >
              <InputNumber min={5} max={300} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item
              name="probeFailureThreshold"
              label={t('services.probeThreshold')}
              rules={[{ required: true }]}
            >
              <InputNumber min={1} max={10} style={{ width: '100%' }} />
            </Form.Item>
          </>
        ) : null}
      </Form>
    </Drawer>
  );
}

function initialValues(service: ConstantServiceView | null): ServiceFormValues {
  if (service === null) {
    return {
      name: '',
      runMode: 'FILE',
      workingDirectory: '',
      restartPolicy: 'ON_FAILURE',
      autoStart: false,
      logMaxBytes: 10 * 1024 * 1024,
      logKeepFiles: 5,
      probeKind: 'NONE',
      probeIntervalSeconds: 30,
      probeFailureThreshold: 3,
    };
  }
  return {
    name: service.name,
    runMode: service.runMode,
    workingDirectory: service.workingDirectory,
    mainClass: service.mainClass ?? undefined,
    jvmArgs: service.jvmArgs ?? undefined,
    args: service.args ?? undefined,
    command: service.command ?? undefined,
    scriptId: service.scriptId ?? undefined,
    restartPolicy: service.restartPolicy,
    autoStart: service.autoStart,
    logMaxBytes: service.logMaxBytes,
    logKeepFiles: service.logKeepFiles,
    probeKind: service.probeKind,
    probePort: service.probePort ?? undefined,
    probePath: service.probePath ?? undefined,
    probeIntervalSeconds: service.probeIntervalSeconds,
    probeFailureThreshold: service.probeFailureThreshold,
  };
}

/** Hidden fields are not part of the write for the selected mode/probe, so they must not count as dirty. */
function sameDraft(draft: Partial<ServiceFormValues>, initial: ServiceFormValues): boolean {
  const keys: (keyof ServiceFormValues)[] = [
    'name',
    'runMode',
    'workingDirectory',
    'restartPolicy',
    'autoStart',
    'logMaxBytes',
    'logKeepFiles',
    'probeKind',
    'probeIntervalSeconds',
    'probeFailureThreshold',
  ];
  if (draft.runMode === 'JAR') {
    keys.push('mainClass', 'jvmArgs', 'args');
  } else if (draft.runMode === 'FILE' || draft.runMode === 'SCRIPT') {
    keys.push('command');
  }
  if (draft.runMode === 'SCRIPT') {
    keys.push('scriptId');
  }
  if (draft.probeKind !== 'NONE') {
    keys.push('probePort');
    if (draft.probeKind === 'HTTP') {
      keys.push('probePath');
    }
  }
  return keys.every((key) => (draft[key] ?? '') === (initial[key] ?? ''));
}

export interface ServiceFormValues {
  name: string;
  runMode: ServiceRunMode;
  workingDirectory: string;
  mainClass?: string;
  jvmArgs?: string;
  args?: string;
  command?: string;
  scriptId?: string;
  restartPolicy: ServiceRestartPolicy;
  autoStart: boolean;
  logMaxBytes?: number;
  logKeepFiles?: number;
  probeKind: ServiceProbeKind;
  probePort?: number;
  probePath?: string;
  probeIntervalSeconds: number;
  probeFailureThreshold: number;
}
