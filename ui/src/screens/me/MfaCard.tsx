// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { SafetyOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Flex,
  Form,
  Input,
  Popconfirm,
  Space,
  Spin,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useState } from 'react';
import { disableMfa, isFailure, readOwnMfa, type MfaStatus } from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { MfaEnrollmentPanel } from './MfaEnrollmentPanel';
import { useReadFailure } from '../../hooks/useReadFailure';

/**
 * The optional card in "my account". It shows the live state and offers the two self-service acts.
 *
 * <p>Enrollment starts only after the operator asks for it. Disabling requires a current code, and the button is
 * not offered only when an explicit deployment policy requires the factor.
 */
export function MfaCard() {
  const onReadFailure = useReport('mfa-status');
  const onWrite = useReport('mfa-write');
  const [status, setStatus] = useState<MfaStatus | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  // The disable card confirms before it submits; the form instance is how the confirmation reaches the
  // same validation path a plain submit would.
  const [form] = Form.useForm();

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await readOwnMfa();
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailure(escalatedFailure([answer]));
    } else {
      setStatus(answer);
      setReadFailure(null);
      onReadFailure(null);
    }
    setLoading(false);
  }, [onReadFailure, setReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const onDisable = async (values: { code: string }) => {
    setBusy(true);
    const answer = await disableMfa(values.code.trim());
    setBusy(false);
    if (answer !== true) {
      onWrite(answer);
      return;
    }
    onWrite(null);
    setNotice(t('mfa.disabled'));
    void reload();
  };

  return (
    <Card
      title={
        <Space size={8}>
          <SafetyOutlined />
          {t('mfa.title')}
        </Space>
      }
      extra={
        <Button size="small" loading={loading} onClick={() => void reload()}>
          {t('common.refresh')}
        </Button>
      }
    >
      <Typography.Paragraph type="secondary">{t('mfa.explainer')}</Typography.Paragraph>
      {notice !== null ? (
        <Alert
          type="success"
          showIcon
          closable
          title={notice}
          style={{ marginBottom: 'var(--lp-space-3)' }}
          onClose={() => setNotice(null)}
        />
      ) : null}
      <InlineFailures failures={[readFailure]} onRetry={() => void reload()} />
      {loading && status === null ? (
        <Spin description={t('mfa.loading')} />
      ) : status === null ? (
        <Typography.Paragraph type="secondary">{t('mfa.unread')}</Typography.Paragraph>
      ) : (
        <Flex vertical gap={12}>
          <Space size={8} wrap>
            <Tag color={status.enrolled ? 'green' : 'default'}>
              {status.enrolled ? t('mfa.enrolled') : t('mfa.notEnrolled')}
            </Tag>
            <Tag color={status.required ? 'orange' : 'default'}>
              {status.required ? t('mfa.required') : t('mfa.optional')}
            </Tag>
          </Space>
          {status.enrolled ? (
            status.required ? (
              <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
                {t('mfa.requiredCannotDisable')}
              </Typography.Paragraph>
            ) : (
              <Form layout="vertical" form={form} onFinish={onDisable} disabled={busy}>
                <Typography.Paragraph type="secondary">{t('mfa.disableBody')}</Typography.Paragraph>
                <Form.Item
                  name="code"
                  label={t('mfa.code')}
                  rules={[{ required: true, message: t('mfa.needCode') }]}
                >
                  <Input autoComplete="one-time-code" inputMode="numeric" maxLength={6} />
                </Form.Item>
                <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
                  <Popconfirm
                    title={t('mfa.disable')}
                    description={t('mfa.disableBody')}
                    okText={t('mfa.disable')}
                    cancelText={t('common.rethink')}
                    okButtonProps={{ danger: true }}
                    onConfirm={() => form.submit()}
                  >
                    <Button danger htmlType="submit" loading={busy}>
                      {t('mfa.disable')}
                    </Button>
                  </Popconfirm>
                </Form.Item>
              </Form>
            )
          ) : (
            <MfaEnrollmentPanel onEnrolled={reload} autoStart={false} />
          )}
        </Flex>
      )}
    </Card>
  );
}
