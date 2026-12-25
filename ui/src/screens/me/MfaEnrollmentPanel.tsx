// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { KeyOutlined } from '@ant-design/icons';
import { Alert, Button, Descriptions, Form, Input, Spin, Typography } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  beginMfaEnrollment,
  confirmMfaEnrollment,
  isFailure,
  type MfaEnrollment,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure, shouldEscalate } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { useReadFailure } from '../../hooks/useReadFailure';

/**
 * The one enrollment form, used by the forced screen and by the optional card in "my account".
 *
 * <p>The forced screen starts immediately. The optional card waits for an explicit click, so merely opening the
 * account page never creates a pending secret. After enrollment starts, the secret is shown once with the
 * {@code otpauth://} URI and takes effect only after a six-digit code is confirmed.
 */
export function MfaEnrollmentPanel(props: {
  onEnrolled: () => Promise<void>;
  autoStart?: boolean;
}) {
  const autoStart = props.autoStart ?? true;
  const onRead = useReport('mfa-enroll-read');
  const onWrite = useReport('mfa-enroll-write');
  const [enrollment, setEnrollment] = useState<MfaEnrollment | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [started, setStarted] = useState(autoStart);
  const [attempt, setAttempt] = useState(0);
  const [loading, setLoading] = useState(autoStart);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);

  // StrictMode mounts this panel twice in development, and the endpoint writes a new pending secret on every
  // call. Two in-flight enrollments used to answer out of order: the screen could show the first secret while the
  // server kept the second, and activation then failed with MFA_INVALID. The sequence number accepts only the
  // newest answer, and the abort stops the older request from landing at all.
  const latest = useRef(0);

  const begin = useCallback(() => {
    setStarted(true);
    setLoading(true);
    setAttempt((value) => value + 1);
  }, []);

  useEffect(() => {
    if (!started) {
      return undefined;
    }
    const controller = new AbortController();
    const mine = ++latest.current;
    let cancelled = false;
    beginMfaEnrollment(controller.signal).then((answer) => {
      if (cancelled || mine !== latest.current) {
        return;
      }
      if (isFailure(answer)) {
        setReadFailure(answer);
        onRead(escalatedFailure([answer]));
      } else {
        setReadFailure(null);
        onRead(null);
        setEnrollment(answer);
      }
      setLoading(false);
    });
    return () => {
      cancelled = true;
      controller.abort();
    };
  }, [attempt, onRead, started, setReadFailure]);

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

  if (!started) {
    return (
      <Button type="primary" onClick={begin}>
        {t('mfa.enroll')}
      </Button>
    );
  }
  if (loading && enrollment === null) {
    return <Spin description={t('mfa.loading')} />;
  }
  if (enrollment === null) {
    const localReadFailure =
      readFailure !== null && !shouldEscalate(readFailure) ? readFailure : null;
    return (
      <>
        <InlineFailures failures={[localReadFailure]} onRetry={begin} />
        <Typography.Paragraph type="secondary">{t('mfa.unread')}</Typography.Paragraph>
        {localReadFailure === null ? <Button onClick={begin}>{t('mfa.retry')}</Button> : null}
      </>
    );
  }

  return (
    <>
      <Typography.Paragraph type="secondary">{t('mfa.enrollExplainer')}</Typography.Paragraph>
      <Descriptions
        column={1}
        size="small"
        items={[
          {
            label: t('mfa.secret'),
            children: (
              <Typography.Text code copyable={{ text: enrollment.secret }}>
                {enrollment.secret}
              </Typography.Text>
            ),
          },
          {
            label: t('mfa.uri'),
            children: (
              <Typography.Text code copyable={{ text: enrollment.otpauthUri }} ellipsis>
                {enrollment.otpauthUri}
              </Typography.Text>
            ),
          },
        ]}
      />
      {notice !== null ? (
        <Alert
          type="success"
          showIcon
          closable
          title={notice}
          style={{ margin: 'var(--lp-space-3) 0' }}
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
        <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
          <Button type="primary" htmlType="submit" loading={busy}>
            {t('mfa.activate')}
          </Button>
        </Form.Item>
      </Form>
    </>
  );
}
