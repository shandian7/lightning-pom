// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { CopyOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Divider, Form, Input, Popconfirm, Space, Typography } from 'antd';
import { useCallback, useState } from 'react';
import { clearBuildHook, setBuildHook, type BuildConfigView } from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { t } from '../../i18n/i18n';

/** The door's own bounds (ConfigureBuildHookUseCase); the form refuses what the control plane would refuse. */
const MIN_SECRET_CHARS = 16;
const MAX_SECRET_CHARS = 256;

function randomSecret(): string {
  const bytes = new Uint8Array(32);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
}

/**
 * One configuration's webhook door, as the config page's hook tab: the trigger URL to paste into the
 * git service, the protocol the sender must speak, and the two operator acts - set (or rotate) the secret,
 * and clear the door.
 *
 * <p>The platform deliberately reads nothing back: no route answers whether a door is installed, and the
 * secret is sealed at the boundary. So this panel claims no installed state - it shows what a successful
 * write receipts, and points at the audit chain for history. The secret field keeps its value after a
 * successful set precisely because this is the last place the plaintext exists.
 */
export function HookPanel(props: { config: BuildConfigView }) {
  const onWriteFailure = useReport('build-hook-write');
  const [form] = Form.useForm<{ secret: string }>();
  const [setting, setSetting] = useState(false);
  const [clearing, setClearing] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);

  const triggerUrl = `${window.location.origin}/api/v1/build-hooks/${props.config.id}`;
  const example = [
    "secret='YOUR_DOOR_SECRET'",
    'ts=$(date +%s)',
    `body='{"ref":"refs/heads/${props.config.branch}"}'`,
    'sig=$(printf \'%s.%s\' "$ts" "$body" | openssl dgst -sha256 -hmac "$secret" | awk \'{print $NF}\')',
    `curl -X POST '${triggerUrl}' \\`,
    '  -H "X-LightningPom-Timestamp: $ts" \\',
    '  -H "X-LightningPom-Signature: sha256=$sig" \\',
    "  -H 'Content-Type: application/json' \\",
    '  --data "$body"',
  ].join('\n');

  const onSet = useCallback(
    async (values: { secret: string }) => {
      setSetting(true);
      const answer = await setBuildHook(props.config.id, values.secret);
      setSetting(false);
      if (answer !== true) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setNotice(t('builds.hook.setDone'));
    },
    [onWriteFailure, props.config.id],
  );

  const onClear = useCallback(async () => {
    setClearing(true);
    const answer = await clearBuildHook(props.config.id);
    setClearing(false);
    if (answer !== true) {
      onWriteFailure(answer);
      return;
    }
    onWriteFailure(null);
    setNotice(t('builds.hook.clearDone'));
  }, [onWriteFailure, props.config.id]);

  return (
    <Card title={t('builds.hook.title', { name: props.config.name })}>
      <Typography.Paragraph type="secondary">{t('builds.hook.explainer')}</Typography.Paragraph>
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

      <Typography.Paragraph strong style={{ marginBottom: 'var(--lp-space-1)' }}>
        {t('builds.hook.url')}
      </Typography.Paragraph>
      <Typography.Paragraph code copyable={{ text: triggerUrl }} style={{ wordBreak: 'break-all' }}>
        {triggerUrl}
      </Typography.Paragraph>

      <Typography.Paragraph strong style={{ marginBottom: 'var(--lp-space-1)' }}>
        {t('builds.hook.protocol')}
      </Typography.Paragraph>
      <Typography.Paragraph type="secondary">{t('builds.hook.protocolBody')}</Typography.Paragraph>

      <Typography.Paragraph strong style={{ marginBottom: 'var(--lp-space-1)' }}>
        <Space size={8}>
          {t('builds.hook.example')}
          <Typography.Text copyable={{ text: example, icon: <CopyOutlined />, tooltips: false }} />
        </Space>
      </Typography.Paragraph>
      <pre
        style={{
          margin: 'var(--lp-space-0) 0 var(--lp-space-4)',
          padding: 'var(--lp-space-3)',
          fontSize: 'var(--lp-font-xs)',
          lineHeight: 1.7,
          borderRadius: 6,
          background: 'var(--lp-panel-2)',
          overflowX: 'auto',
        }}
      >
        {example}
      </pre>

      <Divider />

      <Form form={form} layout="vertical" onFinish={onSet} disabled={setting}>
        <Form.Item
          name="secret"
          label={
            <Space size={8}>
              {t('builds.hook.secret')}
              <Button size="small" onClick={() => form.setFieldsValue({ secret: randomSecret() })}>
                {t('builds.hook.generate')}
              </Button>
            </Space>
          }
          rules={[
            { required: true, message: t('builds.hook.needSecret') },
            { min: MIN_SECRET_CHARS, message: t('builds.hook.secretTooShort') },
            { max: MAX_SECRET_CHARS, message: t('builds.hook.secretTooLong') },
          ]}
          extra={t('builds.hook.secretHint')}
        >
          <Input.Password autoComplete="new-password" spellCheck={false} />
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit" loading={setting}>
            {t('builds.hook.set')}
          </Button>
        </Form.Item>
      </Form>

      <Divider />

      <Popconfirm
        title={t('builds.hook.clearTitle')}
        description={t('builds.hook.clearBody')}
        okText={t('builds.hook.clear')}
        okButtonProps={{ danger: true }}
        cancelText={t('common.rethink')}
        onConfirm={() => void onClear()}
      >
        <Button danger loading={clearing}>
          {t('builds.hook.clear')}
        </Button>
      </Popconfirm>

      <Typography.Paragraph
        type="secondary"
        style={{ marginTop: 'var(--lp-space-4)', marginBottom: 'var(--lp-space-0)' }}
      >
        {t('builds.hook.stateNote')}
      </Typography.Paragraph>
    </Card>
  );
}
