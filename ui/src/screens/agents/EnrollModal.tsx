// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { KeyOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Descriptions,
  Form,
  Input,
  InputNumber,
  Modal,
  Typography,
} from 'antd';
import { useCallback, useEffect, useState } from 'react';
import { createEnrollmentCode, isFailure, type CreatedEnrollmentCode } from '../../api/api';
import { when } from '../../utils/time';
import { useReporter } from '../../components/FailureReporter';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

/**
 * The enrollment-code door, as the machine roster's 纳管 action. It mints a one-shot credential; the code
 * is shown exactly once and never stored in the console.
 */
export function EnrollModal(props: { open: boolean; onClose: () => void }) {
  const writeFailure = useLocalWriteFailure(useReporter(), 'enroll-code');
  const [minted, setMinted] = useState<CreatedEnrollmentCode | null>(null);
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm<{ agentName: string; ttlSeconds: number }>();
  const draft = Form.useWatch([], form) as
    | Partial<{ agentName: string; ttlSeconds: number }>
    | undefined;
  const dirty =
    props.open &&
    minted === null &&
    ((draft?.agentName ?? '').length > 0 || (draft?.ttlSeconds ?? 600) !== 600);
  const close = useCallback(() => {
    form.resetFields();
    setMinted(null);
    writeFailure.clear();
    props.onClose();
  }, [form, props.onClose, writeFailure.clear]);
  const requestClose = useDirtyClose(dirty, close);

  useEffect(() => {
    if (props.open) {
      form.setFieldsValue({ agentName: '', ttlSeconds: 600 });
    }
  }, [form, props.open]);

  const onCreate = useCallback(
    async (values: { agentName: string; ttlSeconds: number }) => {
      setBusy(true);
      const answer = await createEnrollmentCode(values.agentName, values.ttlSeconds);
      setBusy(false);
      if (isFailure(answer)) {
        writeFailure.note(answer);
        return;
      }
      writeFailure.note(null);
      setMinted(answer);
    },
    [writeFailure.note],
  );

  return (
    <Modal
      title={t('enroll.title')}
      open={props.open}
      onCancel={requestClose}
      footer={null}
      destroyOnHidden
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      <Form
        form={form}
        layout="vertical"
        onFinish={onCreate}
        disabled={busy}
        initialValues={{ ttlSeconds: 600 }}
      >
        <Form.Item
          name="agentName"
          label={t('enroll.agentName')}
          rules={[
            { required: true, message: t('enroll.needName') },
            { max: 64, message: t('enroll.nameTooLong') },
          ]}
        >
          <Input placeholder={t('enroll.nameExample')} />
        </Form.Item>
        <Form.Item
          name="ttlSeconds"
          label={t('enroll.ttl')}
          // The bounds live in the form rule, not on the input: an input that clamps on blur would quietly
          // turn 3601 into 3600 and send a request the operator never approved.
          rules={[
            { required: true, message: t('enroll.needTtl') },
            { type: 'number', min: 1, max: 3600, message: t('enroll.ttlRange') },
          ]}
        >
          <InputNumber step={60} style={{ width: 200 }} />
        </Form.Item>
        <Form.Item>
          <Can button="agents.enroll">
            <Button type="primary" htmlType="submit" loading={busy} icon={<KeyOutlined />}>
              {t('enroll.mint')}
            </Button>
          </Can>
        </Form.Item>
      </Form>
      {minted !== null ? (
        <Card size="small" title={t('enroll.minted.title')}>
          <Alert
            type="warning"
            showIcon
            title={t('enroll.once')}
            style={{ marginBottom: 'var(--lp-space-3)' }}
          />
          <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-2)' }}>
            {t('enroll.replaces')}
          </Typography.Paragraph>
          <Typography.Paragraph
            copyable={{ text: minted.code }}
            style={{ marginBottom: 'var(--lp-space-2)' }}
          >
            <Typography.Text code style={{ fontSize: 'var(--lp-font-lg)' }}>
              {minted.code}
            </Typography.Text>
          </Typography.Paragraph>
          <Descriptions
            column={1}
            size="small"
            items={[{ label: t('enroll.expiresAt'), children: when(minted.expiresAtEpochMillis) }]}
          />
        </Card>
      ) : (
        <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
          {t('enroll.noCode')}
        </Typography.Paragraph>
      )}
    </Modal>
  );
}
