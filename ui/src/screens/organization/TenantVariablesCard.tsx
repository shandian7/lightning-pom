// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { KeyOutlined, ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Checkbox, Flex, Form, Input, Space, Typography } from 'antd';
import { ReadableTable } from '../../components/ReadableTable';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  deleteTenantVariable,
  isFailure,
  listTenantVariables,
  setTenantVariable,
  type Page,
  type TenantVariableView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { PageBar } from '../../components/PageBar';
import { t } from '../../i18n/i18n';
import { useReadFailure } from '../../hooks/useReadFailure';
import { tenantVariableColumns } from './tenantVariableColumns';

/**
 * The tenant's environment variables.
 *
 * <p>The table shows names, never values: a sealed value has no read path, and a plaintext one is withheld
 * because this page manages the set rather than displaying it. The form is the only place a value is typed, and
 * the precedence sentence is not decoration - an operator who wonders why a run used a different value than the
 * one on this page needs to know which layer won.
 */
export function TenantVariablesCard() {
  const onReadFailure = useReport('tenant-variables');
  const onWrite = useReport('tenant-variable-write');
  const [rows, setRows] = useState<Page<TenantVariableView> | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [form] = Form.useForm<VariableForm>();
  const secret = Form.useWatch('secret', form) ?? false;

  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listTenantVariables(pageNo, pageSize);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailure(escalatedFailure([answer]));
    } else {
      setRows(answer);
      setReadFailure(null);
      onReadFailure(null);
    }
    setLoading(false);
  }, [onReadFailure, pageNo, pageSize, setReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const onSave = useCallback(
    async (values: VariableForm) => {
      setBusy('save');
      const answer = await setTenantVariable(values.key, {
        value: values.value,
        ...(values.secret === undefined ? {} : { secret: values.secret }),
      });
      setBusy(null);
      if (isFailure(answer)) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      setNotice(t('variables.saved', { key: answer.key }));
      form.resetFields();
      void reload();
    },
    [form, onWrite, reload],
  );

  const onDelete = useCallback(
    async (row: TenantVariableView) => {
      setBusy(`delete:${row.key}`);
      const answer = await deleteTenantVariable(row.key);
      setBusy(null);
      if (isFailure(answer)) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      setNotice(
        answer.removed ? t('variables.deleted', { key: row.key }) : t('variables.deleteMissing'),
      );
      void reload();
    },
    [onWrite, reload],
  );

  const columns = useMemo(() => tenantVariableColumns({ busy, onDelete }), [busy, onDelete]);

  return (
    <Card
      title={
        <Space size={8}>
          <KeyOutlined />
          {t('variables.title')}
        </Space>
      }
      extra={
        <Button
          size="small"
          icon={<ReloadOutlined />}
          loading={loading}
          onClick={() => void reload()}
        >
          {t('common.refresh')}
        </Button>
      }
    >
      <Flex vertical gap={12}>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
          {t('variables.explainer')}
        </Typography.Paragraph>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
          {t('variables.precedence')}
        </Typography.Paragraph>

        {notice !== null ? (
          <Alert type="success" showIcon closable title={notice} onClose={() => setNotice(null)} />
        ) : null}

        {rows?.records.some((row) => row.key.startsWith('AI_')) === true ? (
          <Alert
            type="info"
            showIcon
            title={t('variables.aiLegacyTitle')}
            description={t('variables.aiLegacyBody')}
            action={
              <Button
                size="small"
                onClick={() => {
                  window.location.hash = '/ai/models';
                }}
              >
                {t('variables.aiLegacyAction')}
              </Button>
            }
          />
        ) : null}

        <InlineFailures failures={[readFailure]} onRetry={() => void reload()} />

        <ReadableTable
          tableId="org-variables"
          rowKey="key"
          size="small"
          pagination={false}
          tableLayout="fixed"
          scroll={{ x: 800 }}
          columns={columns}
          loading={loading && rows === null}
          reading={rows?.records ?? null}
          unreadText={t('variables.unread')}
          emptyText={t('variables.empty')}
          toolbarExtra={
            <PageBar
              page={rows}
              marginTop={0}
              onChange={(current, size) => {
                setPageNo(current);
                setPageSize(size);
              }}
            />
          }
        />

        <Form form={form} layout="inline" onFinish={onSave} disabled={busy === 'save'}>
          <Form.Item
            name="key"
            label={t('variables.key')}
            rules={[
              { required: true, message: t('variables.needKey') },
              { pattern: /^[A-Za-z_][A-Za-z0-9_]*$/, message: t('variables.keyHint') },
            ]}
          >
            <Input placeholder="DB_HOST" style={{ width: 200 }} />
          </Form.Item>
          <Form.Item
            name="value"
            label={t('variables.value')}
            rules={[{ required: true, message: t('variables.needValue') }]}
          >
            {/* A plaintext variable is a first-class value: masking it would stop the operator from
                checking what they just typed, and the mistake would only surface at run time. The
                password variant carries new-password so Blink does not treat this dialog as a login
                form and back-fill the neighbouring fields with a saved credential. */}
            {secret ? (
              <Input.Password
                autoComplete="new-password"
                spellCheck={false}
                placeholder={t('variables.secretHint')}
                style={{ width: 240 }}
              />
            ) : (
              <Input placeholder="db.internal" style={{ width: 240 }} />
            )}
          </Form.Item>
          <Form.Item name="secret" label={t('variables.secret')} valuePropName="checked">
            <Checkbox />
          </Form.Item>
          <Form.Item>
            <Button type="primary" htmlType="submit" loading={busy === 'save'}>
              {t('variables.save')}
            </Button>
          </Form.Item>
        </Form>
        <Typography.Paragraph type="secondary" style={{ marginTop: 'var(--lp-space-0)' }}>
          {t('variables.secretHint')}
        </Typography.Paragraph>
      </Flex>
    </Card>
  );
}

type VariableForm = {
  key: string;
  value: string;
  secret?: boolean;
};
