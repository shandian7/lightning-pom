import { KeyOutlined } from '@ant-design/icons';
import { Alert, Button, Descriptions, Form, Input, Spin, Typography } from 'antd';
import { useEffect, useRef, useState } from 'react';
import {
  beginMfaEnrollment,
  confirmMfaEnrollment,
  isFailure,
  type MfaEnrollment,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';

/**
 * The one enrollment form, used by the forced screen and by the optional card in "my account".
 *
 * <p>It asks the control plane for a fresh secret on mount, shows it once with the {@code otpauth://} URI, and
 * activates only after a six-digit code. The secret is never read back from the server, so leaving this panel and
 * returning generates a new pending one.
 */
export function MfaEnrollmentPanel(props: { report: Reporter; onEnrolled: () => Promise<void> }) {
  const onRead = props.report('mfa-enroll-read');
  const onWrite = props.report('mfa-enroll-write');
  const [enrollment, setEnrollment] = useState<MfaEnrollment | null>(null);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);

  // StrictMode mounts this panel twice in development, and the endpoint writes a new pending secret on every
  // call. Two in-flight enrollments used to answer out of order: the screen could show the first secret while the
  // server kept the second, and activation then failed with MFA_INVALID. The sequence number accepts only the
  // newest answer, and the abort stops the older request from landing at all.
  const latest = useRef(0);

  useEffect(() => {
    const controller = new AbortController();
    const mine = ++latest.current;
    let cancelled = false;
    beginMfaEnrollment(controller.signal).then((answer) => {
      if (cancelled || mine !== latest.current) {
        return;
      }
      if (isFailure(answer)) {
        onRead(answer);
      } else {
        onRead(null);
        setEnrollment(answer);
      }
      setLoading(false);
    });
    return () => {
      cancelled = true;
      controller.abort();
    };
  }, [onRead]);

  const onFinish = async (values: { code: string }) => {
    setBusy(true);
    const answer = await confirmMfaEnrollment(values.code.trim());
    setBusy(false);
    if (answer !== true) {
      onWrite(answer);
      return;
    }
    onWrite(null);
    setNotice(t('mfa.activated'));
    await props.onEnrolled();
  };

  if (loading && enrollment === null) {
    return <Spin description={t('mfa.loading')} />;
  }
  if (enrollment === null) {
    return <Typography.Paragraph type="secondary">{t('mfa.unread')}</Typography.Paragraph>;
  }

  return (
    <>
      <Typography.Paragraph type="secondary">{t('mfa.enrollExplainer')}</Typography.Paragraph>
      <Descriptions column={1} size="small">
        <Descriptions.Item label={t('mfa.secret')}>
          <Typography.Text code copyable={{ text: enrollment.secret }}>
            {enrollment.secret}
          </Typography.Text>
        </Descriptions.Item>
        <Descriptions.Item label={t('mfa.uri')}>
          <Typography.Text code copyable={{ text: enrollment.otpauthUri }} ellipsis>
            {enrollment.otpauthUri}
          </Typography.Text>
        </Descriptions.Item>
      </Descriptions>
      {notice !== null ? (
        <Alert
          type="success"
          showIcon
          closable
          title={notice}
          style={{ margin: '12px 0' }}
          onClose={() => setNotice(null)}
        />
      ) : null}
      <Form layout="vertical" onFinish={onFinish} disabled={busy}>
        <Form.Item
          name="code"
          label={t('mfa.code')}
          extra={t('mfa.codeHint')}
          rules={[{ required: true, message: t('mfa.needCode') }]}
        >
          <Input
            prefix={<KeyOutlined />}
            autoComplete="one-time-code"
            inputMode="numeric"
            maxLength={6}
          />
        </Form.Item>
        <Form.Item style={{ marginBottom: 0 }}>
          <Button type="primary" htmlType="submit" loading={busy}>
            {t('mfa.activate')}
          </Button>
        </Form.Item>
      </Form>
    </>
  );
}
