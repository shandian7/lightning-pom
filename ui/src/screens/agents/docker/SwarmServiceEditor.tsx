import { Alert, Button, Drawer, Form, Input, InputNumber, Select, Space } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import type { Agent } from '../../../api/api';
import {
  createSwarmService,
  isFailure,
  updateSwarmService,
  type SwarmServiceSpec,
  type SwarmServiceView,
} from '../../../api/api';
import type { Reporter } from '../../../components/FailureAlert';
import { Can } from '../../../permissions/PermissionProvider';
import { t } from '../../../i18n/i18n';
import { lines } from './swarmLines';

export interface ServiceFormValues {
  name: string;
  mode: 'REPLICATED' | 'GLOBAL';
  replicas: number;
  image: string;
  hostname?: string;
  command?: string;
  args?: string;
  env?: string;
}

/**
 * The whole spec, with the groups this drawer does not show carried through from the row's readback. A null
 * base (create) leaves those groups absent, which means "engine default" on both ends - not an empty group
 * with a different meaning.
 */
export function buildSpec(
  values: ServiceFormValues,
  base: SwarmServiceSpec | null,
): SwarmServiceSpec {
  return {
    name: values.name.trim(),
    mode: values.mode,
    replicas: values.mode === 'GLOBAL' ? 0 : values.replicas,
    image: values.image.trim(),
    hostname: (values.hostname ?? '').trim() || null,
    args: lines(values.args),
    command: lines(values.command),
    env: lines(values.env),
    volumes: base?.volumes ?? [],
    resources: base?.resources ?? null,
    endpoint: base?.endpoint ?? null,
    update: base?.update ?? null,
    rollback: base?.rollback ?? null,
  };
}

export function ServiceEditor(props: {
  agent: Agent;
  open: boolean;
  editing: SwarmServiceView | null;
  report: Reporter;
  onClose: () => void;
  onSaved: (failed: boolean) => void;
}) {
  const { agent, editing, open } = props;
  const onFailure = props.report('docker.swarm.editor');
  const [form] = Form.useForm<ServiceFormValues>();
  const [busy, setBusy] = useState(false);
  // GLOBAL runs one task per node, so a replica count is meaningless: buildSpec already forces 0, and the
  // field is disabled here so the operator is not invited to type a number that would be silently dropped.
  const mode = Form.useWatch('mode', form);
  const spec = editing?.spec ?? null;
  const editable = editing === null || (spec !== null && editing.version !== null);

  useEffect(() => {
    if (!open) {
      return;
    }
    if (editing !== null) {
      form.setFieldsValue({
        name: spec?.name ?? editing.name,
        mode: spec?.mode ?? (editing.mode === 'GLOBAL' ? 'GLOBAL' : 'REPLICATED'),
        replicas: spec?.replicas ?? (editing.replicas > 0 ? editing.replicas : 1),
        image: spec?.image ?? editing.image,
        hostname: spec?.hostname ?? '',
        command: (spec?.command ?? []).join('\n'),
        args: (spec?.args ?? []).join('\n'),
        env: (spec?.env ?? []).join('\n'),
      });
    } else {
      form.setFieldsValue({
        name: '',
        mode: 'REPLICATED',
        replicas: 1,
        image: '',
        hostname: '',
        command: '',
        args: '',
        env: '',
      });
    }
  }, [editing, form, open, spec]);

  const submit = useCallback(async () => {
    const values = await form.validateFields();
    const built = buildSpec(values, spec);
    setBusy(true);
    const answer =
      editing === null || editing.version === null
        ? await createSwarmService(agent.id, built)
        : await updateSwarmService(agent.id, editing.id, editing.version, built);
    setBusy(false);
    if (isFailure(answer)) {
      onFailure(answer);
      props.onSaved(true);
      return;
    }
    onFailure(null);
    props.onSaved(false);
  }, [agent.id, editing, form, onFailure, props, spec]);

  return (
    <Drawer
      title={editing === null ? t('docker.swarm.editor.create') : t('docker.swarm.editor.edit')}
      size={520}
      open={open}
      onClose={props.onClose}
      extra={
        <Space>
          <Button onClick={props.onClose}>{t('common.cancel')}</Button>
          <Can action="MANAGE_DOCKER_SWARM_SERVICE">
            <Button
              type="primary"
              loading={busy}
              disabled={!editable}
              onClick={() => void submit()}
            >
              {t('docker.swarm.save')}
            </Button>
          </Can>
        </Space>
      }
    >
      {!editable ? (
        <Alert type="warning" showIcon title={t('docker.swarm.readbackMissing')} />
      ) : null}
      <Form form={form} layout="vertical" disabled={!editable}>
        <Form.Item name="name" label={t('docker.swarm.column.name')} rules={[{ required: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="image" label={t('docker.swarm.column.image')} rules={[{ required: true }]}>
          <Input placeholder="nginx:1.27" />
        </Form.Item>
        <Space size={12} style={{ display: 'flex' }}>
          <Form.Item name="mode" label={t('docker.swarm.column.mode')} style={{ flex: 1 }}>
            <Select
              options={[
                { value: 'REPLICATED', label: 'REPLICATED' },
                { value: 'GLOBAL', label: 'GLOBAL' },
              ]}
            />
          </Form.Item>
          <Form.Item name="replicas" label={t('docker.swarm.column.replicas')} style={{ flex: 1 }}>
            <InputNumber
              min={1}
              max={10000}
              style={{ width: '100%' }}
              disabled={mode === 'GLOBAL'}
            />
          </Form.Item>
        </Space>
        <Form.Item name="hostname" label={t('docker.swarm.field.hostname')}>
          <Input />
        </Form.Item>
        <Form.Item name="command" label={t('docker.swarm.field.command')}>
          <Input.TextArea rows={2} placeholder={t('docker.swarm.field.onePerLine')} />
        </Form.Item>
        <Form.Item name="args" label={t('docker.swarm.field.args')}>
          <Input.TextArea rows={2} placeholder={t('docker.swarm.field.onePerLine')} />
        </Form.Item>
        <Form.Item name="env" label={t('docker.swarm.field.env')}>
          <Input.TextArea rows={3} placeholder="TZ=UTC" />
        </Form.Item>
      </Form>
    </Drawer>
  );
}
