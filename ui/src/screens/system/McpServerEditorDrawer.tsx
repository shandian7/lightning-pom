// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Drawer, Form, Input, InputNumber, Space, Switch, Typography } from 'antd';
import type { Failure, McpServerView } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { t } from '../../i18n/i18n';
import { editorValues, emptyEditor, type EditorValues } from './mcpServerForm';

export function McpServerEditorDrawer(props: {
  open: boolean;
  editor: McpServerView | null | undefined;
  saving: boolean;
  writeFailure: Failure | null;
  onClose: () => void;
  onClearWriteFailure: () => void;
  onSave: (values: EditorValues) => void;
}) {
  const [form] = Form.useForm<EditorValues>();
  const close = () => {
    form.resetFields();
    props.onClose();
  };
  const editorOpen = props.open;
  const editorTitle =
    props.editor === null ? t('mcp.servers.createTitle') : t('mcp.servers.editTitle');
  return (
    <Drawer
      title={editorTitle}
      open={editorOpen}
      onClose={close}
      size={560}
      destroyOnHidden
      className="lp-mcp-drawer"
      footer={
        <Space>
          <Button onClick={close}>{t('common.cancel')}</Button>
          <Button type="primary" loading={props.saving} onClick={() => form.submit()}>
            {t('common.save')}
          </Button>
        </Space>
      }
    >
      {props.writeFailure ? (
        <div style={{ marginBottom: 'var(--lp-space-3)' }}>
          <InlineFailures failures={[props.writeFailure]} onRetry={props.onClearWriteFailure} />
        </div>
      ) : null}
      <Form<EditorValues>
        key={
          props.editor === null ? 'mcp-server-new' : `mcp-server-${props.editor?.id ?? 'closed'}`
        }
        form={form}
        name="mcp-server-form"
        layout="vertical"
        onFinish={props.onSave}
        initialValues={props.editor == null ? emptyEditor() : editorValues(props.editor)}
        preserve={false}
      >
        <Form.Item
          name={['mcpServer', 'name']}
          label={t('mcp.servers.field.name')}
          rules={[
            { required: true, whitespace: true, message: t('mcp.servers.required') },
            { max: 128 },
          ]}
        >
          <Input maxLength={128} autoComplete="off" />
        </Form.Item>
        <Form.Item
          name={['mcpServer', 'description']}
          label={t('mcp.servers.field.description')}
          rules={[{ max: 500 }]}
        >
          <Input.TextArea rows={3} maxLength={500} showCount />
        </Form.Item>
        <Form.Item
          name={['mcpServer', 'url']}
          label={t('mcp.servers.field.url')}
          rules={[
            { required: true, whitespace: true, message: t('mcp.servers.required') },
            {
              validator: async (_, value?: string) => {
                const raw = value?.trim() ?? '';
                if (raw === '') return;
                let parsed: URL;
                try {
                  parsed = new URL(raw);
                } catch {
                  throw new Error(t('mcp.servers.urlInvalid'));
                }
                if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
                  throw new Error(t('mcp.servers.urlInvalid'));
                }
              },
            },
          ]}
        >
          <Input maxLength={1000} autoComplete="off" placeholder="https://mcp.example.com/mcp" />
        </Form.Item>
        <Form.Item
          name={['mcpServer', 'headers']}
          label={t('mcp.servers.field.headers')}
          extra={
            <Typography.Text type="secondary" className="lp-mcp-editor-hint">
              {t('mcp.servers.headersHint')}
            </Typography.Text>
          }
          validateTrigger={['onBlur', 'onChange']}
          rules={[
            {
              validator: async (_, value?: string) => {
                const raw = value?.trim() ?? '';
                if (raw === '' || raw === 'null') return;
                try {
                  const parsed = JSON.parse(raw) as unknown;
                  if (
                    parsed !== null &&
                    (typeof parsed !== 'object' ||
                      Array.isArray(parsed) ||
                      Object.values(parsed).some((entry) => typeof entry !== 'string'))
                  ) {
                    throw new Error('not a string map');
                  }
                } catch {
                  throw new Error(t('mcp.servers.headers.invalidObject'));
                }
              },
            },
          ]}
        >
          <Input.TextArea
            rows={5}
            autoComplete="off"
            spellCheck={false}
            placeholder={'{\n  "Authorization": "Bearer <secret>"\n}'}
          />
        </Form.Item>
        {props.editor?.hasHeaders ? (
          <Alert
            type="info"
            showIcon
            title={t('mcp.servers.headersConfigured', {
              names: props.editor.headerNames.join(', ') || '—',
            })}
            style={{ marginBottom: 'var(--lp-space-4)' }}
          />
        ) : null}
        <Form.Item
          name={['mcpServer', 'requestTimeoutMillis']}
          label={t('mcp.servers.field.timeout')}
          rules={[{ required: true }]}
        >
          <InputNumber min={5000} max={120000} step={1000} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item
          name={['mcpServer', 'enabled']}
          label={t('mcp.servers.field.enabled')}
          valuePropName="checked"
        >
          <Switch />
        </Form.Item>
      </Form>
    </Drawer>
  );
}
