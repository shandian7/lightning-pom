// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Input, Modal, Space, Tag, Typography } from 'antd';
import { t } from '../../i18n/i18n';
import { bindingResourceTypeKey } from './i18n/labels';
import { BindingSlotSelect, bindingSlots } from './templateBindings';
import type { PipelineTemplatesModel } from './usePipelineTemplates';

export function PipelineTemplateInstantiateModal(props: { panel: PipelineTemplatesModel }) {
  const panel = props.panel;
  return (
    <Modal
      title={t('pipelines.templates.instantiate')}
      open={panel.instantiating != null}
      onOk={() => void panel.instantiate()}
      confirmLoading={panel.busy != null}
      okButtonProps={{
        disabled:
          panel.instanceName.trim().length === 0 ||
          Boolean(panel.instantiating?.shared && !panel.instantiatingPortable),
      }}
      onCancel={panel.closeInstantiate}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        {panel.formError ? <Alert type="error" title={panel.formError} /> : null}
        <Input
          value={panel.instanceName}
          onChange={(event) => panel.patchInstantiate({ instanceName: event.target.value })}
          placeholder={t('common.name')}
        />
        {panel.instantiating?.shared ? (
          <>
            <Alert type="info" title={t('pipelines.templates.portableHint')} />
            {panel.instantiatingPortable ? (
              <Space orientation="vertical" size={12} style={{ width: '100%' }}>
                <Typography.Text strong>{t('pipelines.templates.bindingLabel')}</Typography.Text>
                {bindingSlots(panel.instantiatingPortable).map((slot) => (
                  <Space key={slot.placeholder} orientation="vertical" style={{ width: '100%' }}>
                    <Space wrap size={8}>
                      <Typography.Text code>{slot.placeholder}</Typography.Text>
                      <Tag>{t(bindingResourceTypeKey(slot.resourceType))}</Tag>
                    </Space>
                    {/* A slot binds to one of this tenant's own resources, so it offers a server-searched
                        picker by name instead of asking for an id to be copied from somewhere else. */}
                    <BindingSlotSelect
                      slot={slot}
                      catalog={panel.bindingCatalog}
                      {...(panel.bindingValues[slot.placeholder]
                        ? { value: panel.bindingValues[slot.placeholder] }
                        : {})}
                      onChange={(value) =>
                        panel.patchInstantiate({
                          bindingValues: { ...panel.bindingValues, [slot.placeholder]: value },
                        })
                      }
                    />
                  </Space>
                ))}
              </Space>
            ) : (
              <Typography.Text>{t('pipelines.templates.loadingPortable')}</Typography.Text>
            )}
            <Input.TextArea
              value={panel.parameterJson}
              onChange={(event) => panel.patchInstantiate({ parameterJson: event.target.value })}
              aria-label={t('pipelines.templates.parameterValues')}
              autoSize={{ minRows: 3, maxRows: 8 }}
            />
          </>
        ) : null}
      </Space>
    </Modal>
  );
}
