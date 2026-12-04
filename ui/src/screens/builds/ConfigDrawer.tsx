import {
  Button,
  Drawer,
  Form,
  Input,
  InputNumber,
  Radio,
  Select,
  Space,
  Switch,
  Typography,
} from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  createBuildConfig,
  isFailure,
  repositoryUrl,
  unreachableFailure,
  updateBuildConfig,
  type BuildConfigView,
  type BuildConfigWrite,
  type BuildRepositoryView,
  type BuildType,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';
import { parseArtifactPaths } from './constants';

type ConfigForm = {
  name: string;
  repositoryId: string;
  branch: string;
  type: BuildType;
  buildCommand?: string;
  dockerfile?: string;
  imageTag?: string;
  artifactPaths: string;
  retentionDays: number;
  scheduleCron?: string;
  newCommitOnly?: boolean;
};

/** Normalize absent optional fields: an untouched `undefined` and `null` from the row are the same draft. */
function snapshot(values: Partial<ConfigForm> | undefined): string {
  return JSON.stringify({
    name: values?.name ?? '',
    repositoryId: values?.repositoryId ?? '',
    branch: values?.branch ?? '',
    type: values?.type ?? 'SHELL',
    buildCommand: values?.buildCommand ?? '',
    dockerfile: values?.dockerfile ?? '',
    imageTag: values?.imageTag ?? '',
    artifactPaths: values?.artifactPaths ?? '',
    retentionDays: values?.retentionDays ?? 14,
    scheduleCron: values?.scheduleCron ?? '',
    newCommitOnly: values?.newCommitOnly === true,
  });
}

function initialFor(
  config: BuildConfigView | 'new',
  repositories: BuildRepositoryView[],
): ConfigForm {
  if (config === 'new') {
    return {
      name: '',
      repositoryId: repositories[0]?.id ?? '',
      branch: repositories[0]?.kind === 'SVN' ? 'HEAD' : 'main',
      type: 'SHELL',
      artifactPaths: '',
      retentionDays: 14,
    };
  }
  return {
    name: config.name,
    repositoryId: config.repositoryId,
    branch: config.branch,
    type: config.type,
    buildCommand: config.buildCommand ?? undefined,
    dockerfile: config.dockerfile ?? undefined,
    imageTag: config.imageTag ?? undefined,
    artifactPaths: config.artifactPaths.join('\n'),
    retentionDays: config.retentionDays,
    scheduleCron: config.scheduleCron ?? undefined,
    newCommitOnly: config.newCommitOnly,
  };
}

/**
 * One configuration's form. It owns the request and the two shapes: a shell build has a command and no
 * container fields, a container build the reverse. The optimistic snapshot is the row the operator read, so a
 * second editor's write in between is answered with the conflict the control plane decides, not a silent
 * overwrite.
 */
export function ConfigDrawer(props: {
  config: BuildConfigView | 'new';
  repositories: BuildRepositoryView[];
  report: Reporter;
  onClose: () => void;
  onSaved: (config: BuildConfigView) => void;
}) {
  const writeFailure = useLocalWriteFailure(props.report, 'build-config-write');
  const [saving, setSaving] = useState(false);
  const [form] = Form.useForm<ConfigForm>();
  // Both parents mount this drawer only while editing/creating, so the opening row is the baseline.
  const [initialValues] = useState(() => initialFor(props.config, props.repositories));
  const [draft, setDraft] = useState<Partial<ConfigForm> | null>(null);
  const type = draft?.type ?? (props.config === 'new' ? 'SHELL' : props.config.type);
  const repositoryId = draft?.repositoryId;
  const svn =
    props.repositories.find((repository) => repository.id === repositoryId)?.kind === 'SVN';

  // `initialValues` is consumed by Form.Item registration; writing the snapshot explicitly first makes
  // the whole baseline available even when this effect runs before the conditional fields have mounted.
  useEffect(() => {
    form.setFieldsValue(initialValues);
    setDraft(form.getFieldsValue(true));
  }, [form, initialValues]);

  // An SVN row is a shell build and its ref is HEAD or a revision: swap the two defaults the form writes
  // for the other protocol, and never leave a container type selected where the control plane would refuse it.
  useEffect(() => {
    if (svn) {
      if (form.getFieldValue('type') !== 'SHELL') {
        form.setFieldValue('type', 'SHELL');
      }
      if (form.getFieldValue('branch') === 'main') {
        form.setFieldValue('branch', 'HEAD');
      }
    } else if (form.getFieldValue('branch') === 'HEAD') {
      form.setFieldValue('branch', 'main');
    }
    // Publish both the initial backfill and the protocol-driven branch/type correction. Without this,
    // the first render has no snapshot and an automatic main -> HEAD rewrite could be omitted from dirty.
    setDraft(form.getFieldsValue(true));
  }, [svn, form]);

  const dirty = draft !== null && snapshot(draft) !== snapshot(initialValues);
  const requestClose = useDirtyClose(dirty, props.onClose);

  const onSubmit = useCallback(
    async (values: ConfigForm) => {
      const artifactPaths = parseArtifactPaths(values.artifactPaths);
      if (artifactPaths.length === 0) {
        writeFailure.note({
          kind: 'unknown',
          code: null,
          message: { key: 'builds.configs.needArtifacts' },
          detail: { key: 'common.noRequestSent' },
        });
        return;
      }
      const request: BuildConfigWrite = {
        name: values.name,
        repositoryId: values.repositoryId,
        branch: values.branch,
        type: values.type,
        artifactPaths,
        retentionDays: values.retentionDays,
        scheduleCron: values.scheduleCron?.trim() || undefined,
        newCommitOnly: values.newCommitOnly === true,
        buildCommand: values.type === 'SHELL' ? values.buildCommand : undefined,
        dockerfile: values.type === 'DOCKER' ? values.dockerfile : undefined,
        imageTag: values.type === 'DOCKER' ? values.imageTag : undefined,
      };
      setSaving(true);
      try {
        const answer =
          props.config === 'new'
            ? await createBuildConfig(request)
            : await updateBuildConfig(props.config.id, {
                ...request,
                updatedAtEpochMillis: props.config.updatedAtEpochMillis,
              });
        if (isFailure(answer)) {
          writeFailure.note(answer);
          return;
        }
        writeFailure.note(null);
        props.onSaved(answer);
      } catch (cause) {
        writeFailure.note(unreachableFailure(cause));
      } finally {
        setSaving(false);
      }
    },
    [props, writeFailure.note],
  );

  return (
    <Drawer
      title={t(props.config === 'new' ? 'builds.configs.create' : 'builds.configs.edit')}
      open
      size={640}
      onClose={requestClose}
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      <Form
        form={form}
        layout="vertical"
        initialValues={initialValues}
        onFinish={onSubmit}
        onValuesChange={(_, values) => setDraft(values)}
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
            options={props.repositories.map((repository) => ({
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
          extra={t(
            svn ? 'builds.configs.newCommitOnlySvnHint' : 'builds.configs.newCommitOnlyHint',
          )}
        >
          <Switch />
        </Form.Item>
        <Space>
          <Button type="primary" htmlType="submit" loading={saving}>
            {t('common.save')}
          </Button>
          <Button onClick={requestClose}>{t('common.cancel')}</Button>
        </Space>
        {props.repositories.length === 0 ? (
          <Typography.Paragraph type="warning" style={{ marginTop: 'var(--lp-space-3)' }}>
            {t('builds.configs.noRepository')}
          </Typography.Paragraph>
        ) : null}
      </Form>
    </Drawer>
  );
}
