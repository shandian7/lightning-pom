import type { ServiceProbeKind, ServiceRestartPolicy, ServiceRunMode } from '../../api/api';
import { Alert, Button, Drawer, Form, Input, InputNumber, Select, Switch } from 'antd';
import { useEffect, useState } from 'react';
import type { ConstantServiceView } from '../../api/api';
import { t } from '../../i18n/i18n';

export function ServiceFormDrawer(props: {
  open: boolean;
  service: ConstantServiceView | null;
  onClose: () => void;
  onSave: (values: ServiceFormValues) => Promise<boolean>;
}) {
  const [form] = Form.useForm<ServiceFormValues>();
  const mode = Form.useWatch('runMode', form);
  const probeKind = Form.useWatch('probeKind', form);
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    if (props.open) {
      form.setFieldsValue(
        props.service === null
          ? {
              runMode: 'FILE',
              restartPolicy: 'ON_FAILURE',
              autoStart: false,
              logMaxBytes: 10 * 1024 * 1024,
              logKeepFiles: 5,
              probeKind: 'NONE',
              probeIntervalSeconds: 30,
              probeFailureThreshold: 3,
            }
          : {
              name: props.service.name,
              runMode: props.service.runMode,
              workingDirectory: props.service.workingDirectory,
              mainClass: props.service.mainClass ?? undefined,
              jvmArgs: props.service.jvmArgs ?? undefined,
              args: props.service.args ?? undefined,
              command: props.service.command ?? undefined,
              scriptId: props.service.scriptId ?? undefined,
              restartPolicy: props.service.restartPolicy,
              autoStart: props.service.autoStart,
              logMaxBytes: props.service.logMaxBytes,
              logKeepFiles: props.service.logKeepFiles,
              probeKind: props.service.probeKind,
              probePort: props.service.probePort ?? undefined,
              probePath: props.service.probePath ?? undefined,
              probeIntervalSeconds: props.service.probeIntervalSeconds,
              probeFailureThreshold: props.service.probeFailureThreshold,
            },
      );
    } else {
      form.resetFields();
    }
  }, [form, props.open, props.service]);

  return (
    <Drawer
      open={props.open}
      title={props.service === null ? t('services.new') : t('services.edit')}
      size={520}
      onClose={props.onClose}
      extra={
        <Button
          type="primary"
          loading={saving}
          onClick={async () => {
            const values = await form.validateFields();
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
      }
    >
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
            <Input />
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
