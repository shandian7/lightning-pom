// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Checkbox, Form, Input, InputNumber, Modal, Select, Switch } from 'antd';
import type { FormInstance } from 'antd';
import type { AiProviderView, Failure } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { t } from '../../i18n/i18n';
import {
  MODEL_TYPES,
  newProviderValues,
  providerFormValues,
  type ProviderForm,
} from './aiModelsForm';
import { PROVIDER_PRESETS, providerNameKey } from './presets';

/** The create/edit dialog for an AI provider. */
export function AiProviderDialog(props: {
  editor: AiProviderView | null | undefined;
  sortedCount: number;
  form: FormInstance<ProviderForm>;
  presetChoice: string | undefined;
  busy: string | null;
  error: Failure | null;
  onApplyPreset: (code: string | undefined) => void;
  onCancel: () => void;
  onSubmit: () => Promise<void> | void;
}) {
  const {
    editor,
    sortedCount,
    form,
    presetChoice,
    busy,
    error,
    onApplyPreset,
    onCancel,
    onSubmit,
  } = props;
  return (
    <Modal
      open={editor !== undefined}
      title={
        editor === null
          ? t('ai.models.providerModal.createTitle')
          : t('ai.models.providerModal.editTitle')
      }
      okText={t('common.save')}
      cancelText={t('common.cancel')}
      confirmLoading={busy === 'provider-save'}
      onOk={() => void onSubmit()}
      onCancel={onCancel}
      destroyOnHidden
    >
      <InlineFailures failures={[error]} onRetry={() => {}} />
      {/* Keyed by editor state: every open mounts a fresh form carrying initialValues, so the
            dialog always opens pre-filled (a create defaults to the selected preset row). */}
      <Form
        key={editor === null ? 'lp-ai-provider-new' : `lp-ai-provider-${editor?.id ?? ''}`}
        form={form}
        layout="vertical"
        preserve={false}
        initialValues={
          editor === null
            ? newProviderValues(sortedCount)
            : editor
              ? providerFormValues(editor)
              : undefined
        }
      >
        {editor === null ? (
          <Form.Item name="presetCode" label={t('ai.models.providerPreset')}>
            <Select
              showSearch
              allowClear
              placeholder={t('ai.models.providerPresetPlaceholder')}
              optionFilterProp="label"
              value={presetChoice}
              onChange={(value) => onApplyPreset(value)}
              options={[
                ...PROVIDER_PRESETS.map((preset) => ({
                  value: preset.code,
                  label: `${t(providerNameKey(preset.code) ?? 'common.name')} · ${preset.code}`,
                })),
                { value: '__custom', label: t('ai.models.customProvider') },
              ]}
            />
          </Form.Item>
        ) : null}
        <Form.Item
          name="providerCode"
          label={t('ai.models.code')}
          rules={[{ required: true, message: t('ai.models.required') }]}
        >
          <Input
            disabled={
              editor !== null ||
              (presetChoice !== undefined && presetChoice !== '' && presetChoice !== '__custom')
            }
          />
        </Form.Item>
        <Form.Item
          name="name"
          label={t('ai.models.name')}
          rules={[{ required: true, message: t('ai.models.required') }]}
        >
          <Input />
        </Form.Item>
        <Form.Item name="logoKey" label={t('ai.models.logoKey')} extra={t('ai.models.logoKeyHint')}>
          <Input />
        </Form.Item>
        <Form.Item
          name="baseUrl"
          label={t('ai.models.baseUrl')}
          rules={[{ required: true, message: t('ai.models.required') }]}
        >
          <Input placeholder="https://" />
        </Form.Item>
        <Form.Item
          name="capabilities"
          label={t('ai.models.capabilities')}
          rules={[{ required: true, message: t('ai.models.required') }]}
        >
          <Checkbox.Group
            options={MODEL_TYPES.map((type) => ({
              value: type,
              label: t(`ai.models.type.${type}`),
            }))}
          />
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
      </Form>
    </Modal>
  );
}
