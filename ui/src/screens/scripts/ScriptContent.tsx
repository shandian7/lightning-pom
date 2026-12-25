// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Card, Descriptions, Flex, Form, Popconfirm, Space, Typography } from 'antd';
import { useState } from 'react';
import { deleteScript, isScriptFailure, updateScript, type ScriptView } from '../../api/api';
import { useReporter } from '../../components/FailureReporter';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { Can } from '../../permissions/PermissionProvider';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { BODY_STYLE } from './constants';
import { ScriptForm, type ScriptFormValues } from './ScriptForm';

/**
 * The 内容 tab: the text an operator reviewed, plus the one write that changes it. The body renders exactly
 * as stored - placeholders stay visible, because expansion happens on the control plane and only for a run.
 */
export function ScriptContent(props: {
  script: ScriptView;
  onUpdated: (next: ScriptView) => void;
  onDeleted: () => void;
}) {
  const { script } = props;
  const writeFailure = useLocalWriteFailure(useReporter(), 'script-write');
  const [editing, setEditing] = useState(false);
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm<ScriptFormValues>();
  const draft = Form.useWatch([], form) as Partial<ScriptFormValues> | undefined;
  const currentValues: ScriptFormValues = {
    name: script.name,
    description: script.description,
    body: script.body,
    kind: script.kind,
    defaultArgs: script.defaultArgs,
  };
  const dirty =
    editing &&
    draft !== undefined &&
    (['name', 'description', 'body', 'kind', 'defaultArgs'] as const).some(
      (key) => (draft[key] ?? '') !== (currentValues[key] ?? ''),
    );
  const cancelEdit = () => {
    writeFailure.clear();
    setEditing(false);
  };
  const requestClose = useDirtyClose(dirty, cancelEdit);

  const startEdit = () => {
    writeFailure.clear();
    form.resetFields();
    form.setFieldsValue(currentValues);
    setEditing(true);
  };

  const onSave = async (values: ScriptFormValues) => {
    setBusy(true);
    const answer = await updateScript(script.id, {
      name: values.name,
      description: values.description ?? '',
      body: values.body,
      kind: values.kind,
      defaultArgs: values.defaultArgs ?? '',
      expectedUpdatedAtEpochMillis: script.updatedAtEpochMillis,
    });
    setBusy(false);
    if (isScriptFailure(answer)) {
      writeFailure.note(answer);
      return;
    }
    writeFailure.note(null);
    setEditing(false);
    props.onUpdated(answer);
  };

  const onDelete = async () => {
    setBusy(true);
    const answer = await deleteScript(script.id);
    setBusy(false);
    if (isScriptFailure(answer)) {
      writeFailure.note(answer);
      return;
    }
    writeFailure.note(null);
    props.onDeleted();
  };

  if (editing) {
    return (
      <Card title={t('scripts.edit')}>
        <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
        <ScriptForm
          form={form}
          busy={busy}
          submitLabel={t('scripts.save')}
          onFinish={(values) => void onSave(values)}
          onCancel={requestClose}
        />
      </Card>
    );
  }

  return (
    <Card
      title={t('scripts.content.title')}
      extra={
        <Space size={8}>
          <Can button="scripts.create">
            <Button size="small" onClick={startEdit}>
              {t('scripts.edit')}
            </Button>
          </Can>
          <Can button="scripts.create">
            <Popconfirm
              title={t('scripts.deleteConfirmTitle')}
              description={t('scripts.deleteConfirmBody')}
              okText={t('scripts.deleteOk')}
              cancelText={t('common.rethink')}
              onConfirm={() => void onDelete()}
            >
              <Button size="small" danger loading={busy}>
                {t('scripts.deleteOk')}
              </Button>
            </Popconfirm>
          </Can>
        </Space>
      }
    >
      <Flex vertical gap={12}>
        <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
        <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
          {script.description.length > 0 ? script.description : '—'}
        </Typography.Paragraph>
        <Typography.Text type="secondary">
          {t(script.kind === 'ARGV' ? 'scripts.argv' : 'scripts.body')}
        </Typography.Text>
        <pre style={BODY_STYLE}>{script.body}</pre>
        <Descriptions
          column={1}
          size="small"
          items={[
            {
              label: t('scripts.defaultArgs'),
              children: script.defaultArgs.length > 0 ? script.defaultArgs : t('common.empty'),
            },
            { label: t('scripts.createdAt'), children: when(script.createdAtEpochMillis) },
            { label: t('scripts.createdBy'), children: script.createdBy },
          ]}
        />
      </Flex>
    </Card>
  );
}
