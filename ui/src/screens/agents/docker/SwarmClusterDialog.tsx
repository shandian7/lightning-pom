// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Form, Input, Modal, Switch } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import type { Agent } from '../../../api/api';
import { initSwarm, joinSwarm, leaveSwarm } from '../../../api/api';
import { useReport } from '../../../components/FailureReporter';
import { Can } from '../../../permissions/PermissionProvider';
import { t } from '../../../i18n/i18n';
import { lines } from './swarmLines';

export function ClusterDialog(props: {
  agent: Agent;
  action: 'init' | 'join' | 'leave' | null;
  onClose: () => void;
}) {
  const onFailure = useReport('docker.swarm.cluster');
  const [form] = Form.useForm<{
    confirm?: boolean;
    listenAddr?: string;
    advertiseAddr?: string;
    force?: boolean;
    remoteAddrs?: string;
    joinToken?: string;
    confirmSwarmId?: string;
  }>();
  const [busy, setBusy] = useState(false);
  const action = props.action;

  useEffect(() => {
    if (action !== null) {
      form.resetFields();
      form.setFieldsValue({ confirm: false, force: false });
    }
  }, [action, form]);

  const submit = useCallback(async () => {
    const values = await form.validateFields();
    setBusy(true);
    const answer =
      action === 'init'
        ? await initSwarm(props.agent.id, {
            confirmInit: values.confirm === true,
            ...(values.listenAddr?.trim() ? { listenAddr: values.listenAddr.trim() } : {}),
            ...(values.advertiseAddr?.trim() ? { advertiseAddr: values.advertiseAddr.trim() } : {}),
            force: values.force === true,
          })
        : action === 'join'
          ? await joinSwarm(props.agent.id, {
              confirmJoin: values.confirm === true,
              remoteAddrs: lines(values.remoteAddrs),
              joinToken: (values.joinToken ?? '').trim(),
              ...(values.listenAddr?.trim() ? { listenAddr: values.listenAddr.trim() } : {}),
              ...(values.advertiseAddr?.trim()
                ? { advertiseAddr: values.advertiseAddr.trim() }
                : {}),
            })
          : await leaveSwarm(
              props.agent.id,
              (values.confirmSwarmId ?? '').trim(),
              values.force === true,
            );
    setBusy(false);
    if (answer !== true) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    props.onClose();
  }, [action, form, onFailure, props]);

  const title =
    action === 'init'
      ? t('docker.swarm.cluster.init')
      : action === 'join'
        ? t('docker.swarm.cluster.join')
        : t('docker.swarm.cluster.leave');

  return (
    <Can action="MANAGE_DOCKER_SWARM_CLUSTER">
      <Modal
        title={title}
        open={action !== null}
        forceRender
        onCancel={props.onClose}
        confirmLoading={busy}
        okText={t('docker.swarm.save')}
        // Leaving a swarm is the disruptive half of this dialog; joining or initializing is routine.
        cancelText={action === 'leave' ? t('common.rethink') : t('common.cancel')}
        onOk={() => void submit()}
        okButtonProps={{ danger: action === 'leave' }}
      >
        <Form form={form} layout="vertical">
          {action === 'init' || action === 'join' ? (
            <>
              <Form.Item
                name="confirm"
                valuePropName="checked"
                label={t('docker.swarm.cluster.confirm')}
              >
                <Switch />
              </Form.Item>
              <Form.Item name="listenAddr" label={t('docker.swarm.cluster.listenAddr')}>
                <Input placeholder="0.0.0.0:2377" />
              </Form.Item>
              <Form.Item name="advertiseAddr" label={t('docker.swarm.cluster.advertiseAddr')}>
                <Input placeholder="10.0.0.1:2377" />
              </Form.Item>
            </>
          ) : null}
          {action === 'join' ? (
            <>
              <Form.Item
                name="remoteAddrs"
                label={t('docker.swarm.cluster.remoteAddrs')}
                rules={[{ required: true }]}
              >
                <Input.TextArea rows={2} placeholder="10.0.0.2:2377" />
              </Form.Item>
              <Form.Item
                name="joinToken"
                label={t('docker.swarm.cluster.joinToken')}
                rules={[{ required: true }]}
              >
                <Input.Password />
              </Form.Item>
            </>
          ) : null}
          {action === 'init' ? (
            <Form.Item name="force" valuePropName="checked" label={t('docker.swarm.cluster.force')}>
              <Switch />
            </Form.Item>
          ) : null}
          {action === 'leave' ? (
            <>
              <Form.Item
                name="confirmSwarmId"
                label={t('docker.swarm.cluster.confirmSwarmId')}
                rules={[{ required: true }]}
              >
                <Input />
              </Form.Item>
              <Form.Item
                name="force"
                valuePropName="checked"
                label={t('docker.swarm.cluster.force')}
              >
                <Switch />
              </Form.Item>
            </>
          ) : null}
        </Form>
      </Modal>
    </Can>
  );
}
