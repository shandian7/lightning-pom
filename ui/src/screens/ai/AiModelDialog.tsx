// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Form, Input, InputNumber, Modal, Select, Switch } from 'antd';
import type { FormInstance } from 'antd';
import type { AiModelView, AiProviderView, Failure } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { t } from '../../i18n/i18n';
import { MODEL_TYPES, modelFormValues, type ModelForm } from './aiModelsForm';
import type { ModelPreset } from './presets';

/** The create/edit dialog for an AI model. */
export function AiModelDialog(props: {
  editor: AiModelView | null | undefined;
  seed: ModelPreset | undefined;
  selectedId: string | undefined;
  providerModelsCount: number;
  sorted: AiProviderView[];
  form: FormInstance<ModelForm>;
  busy: string | null;
  error: Failure | null;
  onCancel: () => void;
  onSubmit: () => Promise<void> | void;
}) {
  const {
    editor,
    seed,
    selectedId,
    providerModelsCount,
    sorted,
    form,
    busy,
    error,
    onCancel,
    onSubmit,
  } = props;
  return (
    <Modal
      open={editor !== undefined}
      title={
        editor === null
          ? t('ai.models.modelModal.createTitle')
          : t('ai.models.modelModal.editTitle')
      }
      okText={t('common.save')}
      cancelText={t('common.cancel')}
      confirmLoading={busy === 'model-save'}
      onOk={() => void onSubmit()}
      onCancel={onCancel}
      destroyOnHidden
    >
      <InlineFailures failures={[error]} onRetry={() => {}} />
      {/* Keyed by editor state, so each open mounts the form with initialValues: a create carries
            the selected provider and any preset candidate; an edit carries the row itself. */}
      <Form
        key={editor === null ? 'lp-ai-model-new' : `lp-ai-model-${editor?.id ?? ''}`}
        form={form}
        layout="vertical"
        preserve={false}
        {...(editor === null
          ? {
              initialValues: {
                providerId: selectedId ?? '',
                modelType: seed?.modelType ?? 'CHAT',
                modelName: seed?.modelName ?? '',
                displayName: seed?.modelName ?? '',
                sortOrder: providerModelsCount,
                enabled: true,
                toolCalling: false,
              },
            }
          : editor
            ? { initialValues: modelFormValues(editor) }
            : {})}
      >
        <Form.Item
          name="providerId"
          label={t('ai.models.provider')}
          rules={[{ required: true, message: t('ai.models.required') }]}
        >
          <Select
            showSearch
            optionFilterProp="label"
            disabled={editor === null}
            options={sorted.map((provider) => ({
              value: provider.id,
              label: `${provider.name} · ${provider.providerCode}`,
            }))}
          />
        </Form.Item>
        <Form.Item
          name="modelType"
          label={t('ai.models.modelType')}
          rules={[{ required: true, message: t('ai.models.required') }]}
        >
          <Select
            options={MODEL_TYPES.map((type) => ({
              value: type,
              label: t(`ai.models.type.${type}`),
            }))}
          />
        </Form.Item>
        <Form.Item
          name="modelName"
          label={t('ai.models.modelName')}
          rules={[{ required: true, message: t('ai.models.required') }]}
        >
          <Input />
        </Form.Item>
        <Form.Item
          name="displayName"
          label={t('ai.models.displayName')}
          rules={[{ required: true, message: t('ai.models.required') }]}
        >
          <Input />
        </Form.Item>
        <Form.Item
          name="sortOrder"
          label={t('ai.models.sortOrder')}
          extra={t('ai.models.sortHint')}
        >
          <InputNumber min={0} precision={0} className="lp-ai-full-width" />
        </Form.Item>
        <Form.Item name="enabled" label={t('ai.models.enabledField')} valuePropName="checked">
          <Switch />
        </Form.Item>
        <Form.Item
          name="toolCalling"
          label={t('ai.models.toolCalling')}
          extra={t('ai.models.toolCallingHint')}
          valuePropName="checked"
        >
          <Switch />
        </Form.Item>
      </Form>
    </Modal>
  );
}
