// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { MinusCircleOutlined, PlusOutlined } from '@ant-design/icons';
import { Alert, Button, Form, Input, Select, Space, Switch, Typography } from 'antd';
import type { FormInstance } from 'antd';
import type { Agent, ScriptView } from '../../api/api';
import { FileRootSelect } from '../../components/selectors/domainSelectors';
import { t } from '../../i18n/i18n';

export type ReleaseTargetForm = {
  targetAgentId: string;
  rootId: string;
  path: string;
  replaceExisting?: boolean;
};

export type RecentTarget = {
  targetAgentId: string;
  rootId: string;
  path: string;
  agentName: string;
};

/**
 * The release form's body: the remembered-targets picker, the per-target rows, and the pre/post script
 * picks. The Form instance stays with the modal - the footer's submit button calls `form.submit()` -
 * so this body only draws fields inside the caller's `<Form>`.
 */
export function ReleaseFormBody(props: {
  form: FormInstance;
  scripts: ScriptView[];
  agents: Agent[];
  recent: RecentTarget[];
  appendTarget: (target: RecentTarget) => void;
  duplicateError: string | null;
  initialNotice: string | undefined;
}) {
  const scriptOptions = props.scripts.map((script) => ({ value: script.id, label: script.name }));
  return (
    <>
      {props.initialNotice === undefined ? null : (
        <Alert
          type="info"
          showIcon
          title={props.initialNotice}
          style={{ marginBottom: 'var(--lp-space-3)' }}
        />
      )}
      <Space align="center" style={{ marginBottom: 'var(--lp-space-3)' }}>
        <Select
          aria-label={t('builds.release.recent')}
          value={null}
          style={{ minWidth: 260 }}
          placeholder={t('builds.release.recent')}
          options={props.recent.map((target) => ({
            value: `${target.targetAgentId}\u0000${target.rootId}\u0000${target.path}`,
            label: `${target.agentName} · ${target.rootId}/${target.path}`,
          }))}
          onChange={(value: string) => {
            const found = props.recent.find(
              (target) =>
                `${target.targetAgentId}\u0000${target.rootId}\u0000${target.path}` === value,
            );
            if (found !== undefined) {
              props.appendTarget(found);
            }
          }}
        />
        <Typography.Text type="secondary">{t('builds.release.remembered')}</Typography.Text>
      </Space>
      <Form.List
        name="targets"
        rules={[
          {
            validator: async (_rule, value: ReleaseTargetForm[] | undefined) => {
              if (value === undefined || value.length === 0) {
                throw new Error(t('builds.release.needTargets'));
              }
            },
          },
        ]}
      >
        {(fields, { add, remove }, { errors }) => (
          <>
            {fields.map(({ key, name, ...rest }) => (
              <Space key={key} align="baseline" style={{ display: 'flex' }}>
                <Form.Item
                  {...rest}
                  name={[name, 'targetAgentId']}
                  rules={[{ required: true, message: t('builds.release.needTarget') }]}
                >
                  <Select
                    style={{ width: 190 }}
                    aria-label={t('builds.release.target')}
                    options={props.agents.map((agent) => ({ value: agent.id, label: agent.name }))}
                    placeholder={
                      props.agents.length === 0
                        ? t('builds.release.agentsEmpty')
                        : t('builds.release.target')
                    }
                  />
                </Form.Item>
                <Form.Item
                  noStyle
                  shouldUpdate={(prev, cur) =>
                    prev?.targets?.[name]?.targetAgentId !== cur?.targets?.[name]?.targetAgentId ||
                    prev?.targets?.[name]?.rootId !== cur?.targets?.[name]?.rootId
                  }
                >
                  {({ getFieldValue }) => {
                    const targetAgentId = String(
                      getFieldValue(['targets', name, 'targetAgentId']) ?? '',
                    );
                    const currentRoot = String(getFieldValue(['targets', name, 'rootId']) ?? '');
                    return (
                      <Form.Item
                        {...rest}
                        name={[name, 'rootId']}
                        rules={[{ required: true, message: t('builds.release.needRoot') }]}
                      >
                        <FileRootSelect
                          agentId={targetAgentId}
                          style={{ width: 150 }}
                          ariaLabel={t('builds.release.root')}
                          placeholder={t('builds.release.root')}
                          initialOptions={
                            currentRoot !== ''
                              ? [{ value: currentRoot, label: currentRoot }]
                              : undefined
                          }
                        />
                      </Form.Item>
                    );
                  }}
                </Form.Item>
                <Form.Item
                  {...rest}
                  name={[name, 'path']}
                  rules={[{ required: true, message: t('builds.release.needPath') }]}
                >
                  <Input
                    style={{ width: 220 }}
                    aria-label={t('builds.release.path')}
                    placeholder="apps/widget"
                  />
                </Form.Item>
                <Form.Item
                  {...rest}
                  name={[name, 'replaceExisting']}
                  valuePropName="checked"
                  label={t('builds.release.replace')}
                >
                  <Switch aria-label={t('builds.release.replace')} />
                </Form.Item>
                <Button
                  type="text"
                  danger
                  icon={<MinusCircleOutlined />}
                  aria-label={t('builds.release.removeTarget')}
                  disabled={fields.length === 1}
                  onClick={() => remove(name)}
                />
              </Space>
            ))}
            <Button
              type="dashed"
              icon={<PlusOutlined />}
              onClick={() => add({ rootId: 'files', path: '' })}
            >
              {t('builds.release.addTarget')}
            </Button>
            <Form.ErrorList errors={errors} />
          </>
        )}
      </Form.List>
      {props.duplicateError === null ? null : (
        <Typography.Text type="danger">{props.duplicateError}</Typography.Text>
      )}
      <Form.Item name="preScriptId" label={t('builds.release.preScript')}>
        <Select
          allowClear
          options={scriptOptions}
          placeholder={
            props.scripts.length === 0 ? t('builds.release.scriptsEmpty') : t('builds.release.none')
          }
        />
      </Form.Item>
      <Form.Item name="postScriptId" label={t('builds.release.postScript')}>
        <Select
          allowClear
          options={scriptOptions}
          placeholder={
            props.scripts.length === 0 ? t('builds.release.scriptsEmpty') : t('builds.release.none')
          }
        />
      </Form.Item>
    </>
  );
}
