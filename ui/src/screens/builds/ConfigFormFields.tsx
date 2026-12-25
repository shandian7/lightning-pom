// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Form, Input, InputNumber, Radio, Select, Space, Switch, Typography } from 'antd';
import type { FormInstance } from 'antd';
import { repositoryUrl, type BuildRepositoryView, type BuildType } from '../../api/api';
import { t } from '../../i18n/i18n';
import type { ConfigForm } from './configDrawerModel';

/** The build configuration fields; the drawer owns loading, dirty tracking and the request. */
export function ConfigFormFields(props: {
  form: FormInstance<ConfigForm>;
  initialValues: ConfigForm;
  saving: boolean;
  repositories: BuildRepositoryView[];
  svn: boolean;
  type: BuildType;
  onDraft: (values: ConfigForm) => void;
  onFinish: (values: ConfigForm) => void;
  onCancel: () => void;
}) {
  const { form, initialValues, saving, repositories, svn, type, onDraft, onFinish, onCancel } =
    props;
  return (
    <Form
      form={form}
      layout="vertical"
      initialValues={initialValues}
      onFinish={onFinish}
      onValuesChange={(_, values) => onDraft(values)}
      disabled={saving}
    >
      <Form.Item
        name="name"
        label={t('builds.configs.name')}
        rules={[
          { required: true, message: t('builds.configs.needName') },
          { max: 64, message: t('builds.configs.nameTooLong') },
        ]}
      >
        <Input />
      </Form.Item>
      <Form.Item
        name="repositoryId"
        label={t('builds.configs.repository')}
        rules={[{ required: true, message: t('builds.configs.needRepository') }]}
      >
        <Select
          options={repositories.map((repository) => ({
            value: repository.id,
            label: repositoryUrl(repository),
          }))}
          placeholder={t('builds.configs.noRepository')}
        />
      </Form.Item>
      <Form.Item
        name="branch"
        label={t(svn ? 'builds.configs.revision' : 'builds.configs.branch')}
        rules={[
          {
            required: true,
            message: t(svn ? 'builds.configs.needRevision' : 'builds.configs.needBranch'),
          },
        ]}
        extra={svn ? t('builds.configs.revisionHint') : undefined}
      >
        <Input placeholder={svn ? 'HEAD' : 'main'} />
      </Form.Item>
      <Form.Item name="type" label={t('builds.configs.type')}>
        <Radio.Group
          options={[
            { label: t('builds.configs.type.shell'), value: 'SHELL' },
            ...(svn ? [] : [{ label: t('builds.configs.type.docker'), value: 'DOCKER' }]),
          ]}
        />
      </Form.Item>
      {type === 'SHELL' ? (
        <Form.Item
          name="buildCommand"
          label={t('builds.configs.command')}
          rules={[{ required: true, message: t('builds.configs.needCommand') }]}
        >
          <Input.TextArea rows={6} spellCheck={false} />
        </Form.Item>
      ) : (
        <>
          <Form.Item name="dockerfile" label={t('builds.configs.dockerfile')}>
            <Input placeholder="Dockerfile" />
          </Form.Item>
          <Form.Item
            name="imageTag"
            label={t('builds.configs.imageTag')}
            rules={[{ required: true, message: t('builds.configs.needImageTag') }]}
          >
            <Input placeholder="registry.example.com/team/app:1.2" />
          </Form.Item>
        </>
      )}
      <Form.Item
        name="artifactPaths"
        label={t('builds.configs.artifactPaths')}
        rules={[{ required: true, message: t('builds.configs.needArtifacts') }]}
        extra={t('builds.configs.artifactHint')}
      >
        <Input.TextArea rows={4} spellCheck={false} placeholder={'target/app.jar\ndist'} />
      </Form.Item>
      <Form.Item
        name="retentionDays"
        label={t('builds.configs.retentionDays')}
        rules={[{ required: true, message: t('builds.configs.needRetention') }]}
      >
        <InputNumber min={1} max={365} style={{ width: 160 }} />
      </Form.Item>
      <Form.Item
        name="scheduleCron"
        label={t('builds.configs.scheduleCron')}
        extra={t('builds.configs.scheduleHint')}
      >
        <Input placeholder="0 3 * * *" />
      </Form.Item>
      <Form.Item
        name="newCommitOnly"
        label={t('builds.configs.newCommitOnly')}
        valuePropName="checked"
        extra={t(svn ? 'builds.configs.newCommitOnlySvnHint' : 'builds.configs.newCommitOnlyHint')}
      >
        <Switch />
      </Form.Item>
      <Space>
        <Button type="primary" htmlType="submit" loading={saving}>
          {t('common.save')}
        </Button>
        <Button onClick={onCancel}>{t('common.cancel')}</Button>
      </Space>
      {repositories.length === 0 ? (
        <Typography.Paragraph type="warning" style={{ marginTop: 'var(--lp-space-3)' }}>
          {t('builds.configs.noRepository')}
        </Typography.Paragraph>
      ) : null}
    </Form>
  );
}
