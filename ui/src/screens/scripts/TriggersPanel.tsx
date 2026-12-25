// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { CopyOutlined, ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Space, Typography } from 'antd';
import type { ScriptView } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { LocalWriteFailure } from '../../components/LocalWriteFailure';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { TriggerCreateForm } from './TriggerCreateForm';
import { triggerColumns } from './triggerColumns';
import { useTriggersPanel } from './useTriggersPanel';

/**
 * The public doors a script owns, as the script page's 触发器 tab.
 *
 * <p>Two facts drive the whole panel. The token is shown exactly once - creation is the only answer that ever
 * carries it - so the newly minted value stays in a dismissible alert with a copy button and is never part of
 * the list. And the target plus the parameter set are frozen at creation, which is what keeps a leaked token
 * from becoming an arbitrary command: the form collects them once, and the table then only reads them back.
 */
export function TriggersPanel(props: { script: ScriptView }) {
  const panel = useTriggersPanel(props.script);
  const {
    rows,
    agents,
    readFailures,
    loading,
    busy,
    minted,
    notice,
    formError,
    writeFailure,
    reload,
  } = panel;
  const columns = triggerColumns({ agents, busy, onRevoke: panel.onRevoke });

  return (
    <Space orientation="vertical" size={16} style={{ width: '100%' }}>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
        {t('scripts.triggers.explainer')}
      </Typography.Paragraph>

      {minted !== null ? (
        <Alert
          type="warning"
          showIcon
          closable
          title={t('scripts.triggers.tokenTitle', { name: minted.name })}
          description={
            <Space orientation="vertical" size={8} style={{ width: '100%' }}>
              <Typography.Text code copyable>
                {minted.token}
              </Typography.Text>
              <Space size={8}>
                <Button
                  size="small"
                  icon={<CopyOutlined />}
                  onClick={() => {
                    void navigator.clipboard?.writeText(minted.token);
                  }}
                >
                  {t('scripts.triggers.copy')}
                </Button>
                <Typography.Text type="secondary">
                  {t('scripts.triggers.tokenHint')}
                </Typography.Text>
              </Space>
            </Space>
          }
          onClose={() => panel.setMinted(null)}
        />
      ) : null}

      {notice !== null ? (
        <Alert
          type="success"
          showIcon
          closable
          title={notice}
          onClose={() => panel.setNotice(null)}
        />
      ) : null}

      {formError !== null ? (
        <Alert
          type="error"
          showIcon
          closable
          title={formError}
          onClose={() => panel.setFormError(null)}
        />
      ) : null}

      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />

      <Space size={8}>
        <Button
          size="small"
          icon={<ReloadOutlined />}
          loading={loading}
          onClick={() => void reload()}
        >
          {t('common.refresh')}
        </Button>
      </Space>

      <InlineFailures
        failures={[readFailures.triggers, readFailures.agents]}
        onRetry={() => void reload()}
      />

      <ReadableTable
        tableId="script-triggers"
        rowKey="id"
        size="small"
        pagination={false}
        tableLayout="fixed"
        scroll={{ x: 860 }}
        columns={columns}
        loading={loading && rows === null}
        reading={rows?.records ?? null}
        unreadText={t('scripts.triggers.unread')}
        emptyText={t('scripts.triggers.empty')}
      />

      <TriggerCreateForm
        form={panel.form}
        agents={agents}
        creating={busy === 'create'}
        onCreate={panel.onCreate}
      />
    </Space>
  );
}
