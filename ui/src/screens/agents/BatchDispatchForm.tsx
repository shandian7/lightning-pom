// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Form, Input, InputNumber, Select, Space } from 'antd';
import type { FormInstance } from 'antd';
import type { ReactNode } from 'react';
import type { ScriptView } from '../../api/api';
import { AssetSelect } from '../../components/selectors/domainSelectors';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import type { DispatchForm } from './batchModel';

/** One NAME + value pair in the batch dispatch form: both child lists share the shape and rules. */
function BatchKeyValueItem(props: { fieldName: number; valueField: string; children: ReactNode }) {
  return (
    <>
      <Form.Item
        name={[props.fieldName, 'name']}
        rules={[{ required: true }, { pattern: /^[A-Za-z_][A-Za-z0-9_]*$/ }]}
        style={{ marginBottom: 'var(--lp-space-0)' }}
      >
        <Input placeholder="NAME" style={{ width: 160 }} />
      </Form.Item>
      <Form.Item
        name={[props.fieldName, props.valueField]}
        rules={[{ required: true }]}
        style={{ marginBottom: 'var(--lp-space-0)' }}
      >
        {props.children}
      </Form.Item>
    </>
  );
}

export function BatchDispatchForm(props: {
  form: FormInstance<DispatchForm>;
  scripts: ScriptView[] | null;
  dispatching: boolean;
  onDispatch: (values: DispatchForm) => void | Promise<void>;
}) {
  return (
    <Form
      form={props.form}
      layout="vertical"
      onFinish={(values) => void props.onDispatch(values)}
      disabled={props.dispatching}
    >
      <Form.Item name="scriptId" label={t('batch.script')} rules={[{ required: true }]}>
        <Select
          placeholder={t('batch.scriptPlaceholder')}
          options={(props.scripts ?? []).map((script) => ({
            value: script.id,
            label: `${script.name}（${script.kind}）`,
          }))}
        />
      </Form.Item>
      <Form.Item
        name="concurrency"
        label={t('batch.concurrency')}
        initialValue={4}
        extra={t('batch.concurrencyExtra')}
      >
        <InputNumber min={1} max={10} step={1} style={{ width: 160 }} />
      </Form.Item>
      <Form.Item name="timeoutMinutes" label={t('batch.timeoutMinutes')} initialValue={5}>
        <InputNumber min={1} max={30} step={1} style={{ width: 160 }} />
      </Form.Item>
      <Form.Item label={t('batch.variables')} extra={t('batch.variablesExtra')}>
        <Form.List name="variables">
          {(fields, { add, remove }) => (
            <Space orientation="vertical" size={4} style={{ width: '100%' }}>
              {fields.map((field) => (
                <Space key={field.key} align="baseline" style={{ width: '100%' }}>
                  <BatchKeyValueItem fieldName={field.name} valueField="value">
                    <Input placeholder={t('batch.variableValue')} style={{ width: 260 }} />
                  </BatchKeyValueItem>
                  <Button size="small" onClick={() => remove(field.name)}>
                    {t('batch.remove')}
                  </Button>
                </Space>
              ))}
              <Button size="small" onClick={() => add({ name: '', value: '' })}>
                {t('batch.addVariable')}
              </Button>
            </Space>
          )}
        </Form.List>
      </Form.Item>
      <Form.Item label={t('batch.secretRefs')} extra={t('batch.secretRefsExtra')}>
        <Form.List name="secrets">
          {(fields, { add, remove }) => (
            <Space orientation="vertical" size={4} style={{ width: '100%' }}>
              {fields.map((field) => (
                <Space key={field.key} align="baseline" style={{ width: '100%' }}>
                  <BatchKeyValueItem fieldName={field.name} valueField="assetId">
                    <AssetSelect
                      ariaLabel={t('batch.assetId')}
                      placeholder={t('batch.assetId')}
                      style={{ width: 260 }}
                    />
                  </BatchKeyValueItem>
                  <Button size="small" onClick={() => remove(field.name)}>
                    {t('batch.remove')}
                  </Button>
                </Space>
              ))}
              <Button size="small" onClick={() => add({ name: '', assetId: '' })}>
                {t('batch.addSecret')}
              </Button>
            </Space>
          )}
        </Form.List>
      </Form.Item>
      <Form.Item>
        <Can button="agents.dispatch">
          <Button type="primary" htmlType="submit" loading={props.dispatching}>
            {t('batch.submit')}
          </Button>
        </Can>
      </Form.Item>
    </Form>
  );
}
