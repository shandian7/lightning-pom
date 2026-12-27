// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlayCircleOutlined } from '@ant-design/icons';
import { Button, Form, Input, InputNumber, Select, Space, Tag, Typography } from 'antd';
import type { ScriptView } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { SecretRefRows } from '../../components/SecretRefRows';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { ScriptRunResultCard } from './ScriptRunResultCard';
import { BODY_STYLE } from './constants';
import { useScriptRun } from './useScriptRun';

/**
 * One script's run form, as the script page's 运行 tab. This used to be a drawer off the library row; on the
 * object page it is the place the dispatch is prepared, and the result stays on the same tab rather than
 * floating over the list.
 */
export function RunPanel(props: { script: ScriptView; onRan: () => void }) {
  const run = useScriptRun(props.script, props.onRan);
  const { agents, agentsUnread, readFailures, agentId, executing, result, form } = run;

  return (
    <Space orientation="vertical" size={16} style={{ width: '100%' }}>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
        {t(props.script.kind === 'ARGV' ? 'scripts.runArgvHint' : 'scripts.runBodyHint')}
      </Typography.Paragraph>
      <pre style={{ ...BODY_STYLE, maxHeight: 180 }}>{props.script.body}</pre>

      <InlineFailures failures={[readFailures.agents]} onRetry={run.retryAgents} />

      <Form
        form={form}
        layout="vertical"
        onFinish={run.onSubmit}
        disabled={executing}
        initialValues={{ timeoutMillis: 60_000 }}
      >
        <Form.Item label={t('scripts.pickAgent')} required>
          <Select
            aria-label={t('scripts.pickAgent')}
            style={{ width: '100%' }}
            value={agentId ?? undefined}
            onChange={(value) => run.setAgentId(value ?? null)}
            loading={agents === null}
            placeholder={t('scripts.pickAgent')}
            options={(agents ?? []).map((agent) => ({
              value: agent.id,
              label:
                agent.revokedAtEpochMillis !== null
                  ? t('transfers.revokedOption', { name: agent.name })
                  : agent.name,
              disabled: agent.revokedAtEpochMillis !== null,
            }))}
          />
          {agentsUnread ? (
            <Typography.Text type="warning">{t('scripts.agentUnread')}</Typography.Text>
          ) : (agents?.every((agent) => agent.revokedAtEpochMillis !== null) ?? false) ? (
            <Typography.Text type="warning">{t('scripts.runNoAgents')}</Typography.Text>
          ) : null}
        </Form.Item>
        {agentId === null ? null : (
          <Typography.Text type="secondary" style={{ marginTop: -12, display: 'block' }}>
            {t('scripts.runTarget', {
              name: agents?.find((agent) => agent.id === agentId)?.name ?? agentId,
            })}
          </Typography.Text>
        )}
        <Form.Item name="variables" label={t('scripts.variables')}>
          <Input.TextArea rows={3} spellCheck={false} placeholder={t('scripts.variablesExample')} />
        </Form.Item>
        <Typography.Paragraph type="secondary" style={{ marginTop: -12 }}>
          {t('scripts.variablesHint')}
        </Typography.Paragraph>
        <Form.Item name="secretRefs" label={t('scripts.secretRefs')}>
          <SecretRefRows
            disabled={executing}
            labels={{
              name: t('scripts.secretName'),
              asset: t('scripts.secretAsset'),
              add: t('scripts.addSecret'),
              remove: t('common.delete'),
            }}
          />
        </Form.Item>
        <Typography.Paragraph type="secondary" style={{ marginTop: -12 }}>
          {t('scripts.secretRefsHint')}
        </Typography.Paragraph>
        <Form.Item
          name="timeoutMillis"
          label={t('scripts.timeout')}
          rules={[
            { required: true, message: t('scripts.needTimeout') },
            {
              type: 'number',
              min: 1,
              max: 600_000,
              message: t('scripts.timeoutRange'),
            },
          ]}
        >
          <InputNumber min={1} max={600_000} style={{ width: 240 }} />
        </Form.Item>
        <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
          {/* Running a script dispatches a command on a machine, so the same door that guards the machine
              console guards this form's submit. The gate wraps a single control: a form item injects its
              value into one child, and a fragment in between would swallow that. */}
          <Can button="agents.dispatch">
            <Button
              type="primary"
              htmlType="submit"
              loading={executing}
              icon={<PlayCircleOutlined />}
            >
              {t('scripts.runSubmit')}
            </Button>
          </Can>
        </Form.Item>
        <Tag style={{ marginInlineStart: 8 }}>{t('scripts.runSync')}</Tag>
      </Form>

      {result !== null ? <ScriptRunResultCard result={result} /> : null}
    </Space>
  );
}
