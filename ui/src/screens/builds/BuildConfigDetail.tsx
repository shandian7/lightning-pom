import { ArrowLeftOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Flex, Popconfirm, Space, Spin, Tabs, Tag, Typography } from 'antd';
import { useEffect, useState } from 'react';
import {
  deleteBuildConfig,
  isFailure,
  readBuildConfig,
  repositoryUrl,
  startBuildRun,
  type BuildConfigView,
  type BuildRepositoryView,
} from '../../api/api';
import { when } from '../../utils/time';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { ConfigDrawer } from './ConfigDrawer';
import { HookPanel } from './HookPanel';
import { ReleasePanel } from './ReleasePanel';
import { RunModal } from './BuildsTables';
import { RunsPanel } from './RunsPanel';
import { useReadFailure } from '../../hooks/useReadFailure';

export const BUILD_CONFIG_SECTIONS = ['runs', 'hook', 'release'] as const;
export type BuildConfigSection = (typeof BUILD_CONFIG_SECTIONS)[number];

export function buildConfigSectionOf(value: string | undefined): BuildConfigSection {
  return (BUILD_CONFIG_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as BuildConfigSection)
    : 'runs';
}

/**
 * One build configuration as its own page. The builds screen used to stack the repository table and the
 * config table and carry the runs, the hook and the release flow as drawers off each config row; the tab
 * bar is the split between the three jobs a config has. The section is a hash segment
 * (`#/builds/configs/<id>/release`), so a hand-over link opens the same tab.
 */
export function BuildConfigDetail(props: {
  configId: string;
  initialConfig: BuildConfigView | null;
  section: BuildConfigSection;
  autoOpenRunId?: string | null;
  autoOpenReleaseId?: string | null;
  repositories: BuildRepositoryView[];
  onSection: (next: BuildConfigSection) => void;
  onBack: () => void;
  onListChanged: () => void;
  report: Reporter;
}) {
  const onRead = props.report('build-detail');
  const onWriteFailure = props.report('build-write');
  const [readFailure, setReadFailure] = useReadFailure();
  const [readEpoch, setReadEpoch] = useState(0);
  const [config, setConfig] = useState<BuildConfigView | null>(() =>
    props.initialConfig !== null && props.initialConfig.id === props.configId
      ? props.initialConfig
      : null,
  );
  const [loading, setLoading] = useState(config === null);
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [editing, setEditing] = useState(false);
  const [runTarget, setRunTarget] = useState(false);
  const [push, setPush] = useState(false);
  const [starting, setStarting] = useState(false);
  const [openRunId, setOpenRunId] = useState<string | null>(props.autoOpenRunId ?? null);

  useEffect(() => {
    setOpenRunId(props.autoOpenRunId ?? null);
  }, [props.autoOpenRunId, props.configId]);

  useEffect(() => {
    if (props.initialConfig !== null && props.initialConfig.id === props.configId) {
      setConfig(props.initialConfig);
      setLoading(false);
    }
  }, [props.configId, props.initialConfig]);

  useEffect(() => {
    if (config !== null && config.id === props.configId) {
      setLoading(false);
      return;
    }
    let live = true;
    setLoading(true);
    void readBuildConfig(props.configId).then((answer) => {
      if (!live) {
        return;
      }
      setLoading(false);
      if (isFailure(answer)) {
        setReadFailure(answer);
        onRead(escalatedFailure([answer]));
        setConfig(null);
        return;
      }
      setReadFailure(null);
      onRead(null);
      setConfig(answer);
    });
    return () => {
      live = false;
    };
  }, [config, onRead, props.configId, readEpoch, setReadFailure]);

  const repository = config?.repositoryId
    ? props.repositories.find((row) => row.id === config.repositoryId)
    : undefined;

  const onStartRun = async () => {
    if (config === null) {
      return;
    }
    setStarting(true);
    // The switch is the operator's decision: a SHELL build has nothing to push, and a DOCKER build pushes
    // only when the switch is on. Wiring it to the type alone made the control decorative.
    const answer = await startBuildRun(config.id, { push: push && config.type === 'DOCKER' });
    setStarting(false);
    if (isFailure(answer)) {
      onWriteFailure(answer);
      return;
    }
    onWriteFailure(null);
    setRunTarget(false);
    setPush(false);
    setNotice(t('builds.runs.started'));
    setOpenRunId(answer.runId);
    props.onSection('runs');
  };

  const onDelete = async () => {
    if (config === null) {
      return;
    }
    setBusy(`config:${config.id}`);
    const answer = await deleteBuildConfig(config.id);
    setBusy(null);
    if (isFailure(answer)) {
      onWriteFailure(answer);
      return;
    }
    onWriteFailure(null);
    props.onListChanged();
    props.onBack();
  };

  const onSaved = (saved: BuildConfigView) => {
    setConfig(saved);
    setEditing(false);
    setNotice(t('builds.configs.updated', { name: saved.name }));
    props.onListChanged();
  };

  return (
    <>
      <div className="lp-detail-head">
        <Button
          type="text"
          className="lp-detail-back"
          icon={<ArrowLeftOutlined />}
          onClick={props.onBack}
        >
          {t('builds.detail.back')}
        </Button>
        {config !== null ? (
          <Flex vertical gap={4}>
            <Typography.Title level={2} className="lp-detail-title">
              {config.name}
            </Typography.Title>
            <Space size={10} wrap className="lp-detail-meta">
              <Tag>{config.type}</Tag>
              <Typography.Text type="secondary">
                {repository === undefined ? '—' : repositoryUrl(repository)}
              </Typography.Text>
              <Typography.Text type="secondary">
                {t('builds.configs.branch')}: {config.branch}
              </Typography.Text>
              <Typography.Text type="secondary">
                {t('builds.configs.updatedAt')}: {when(config.updatedAtEpochMillis)}
              </Typography.Text>
            </Space>
          </Flex>
        ) : null}
      </div>

      {loading ? (
        <Card>
          <Spin description={t('builds.configs.loading')} />
        </Card>
      ) : config === null ? (
        <Card>
          <Space orientation="vertical" size={12} style={{ width: '100%' }}>
            <InlineFailures
              failures={[readFailure]}
              onRetry={() => setReadEpoch((value) => value + 1)}
            />
            <Typography.Text type="secondary">{t('builds.detail.unread')}</Typography.Text>
          </Space>
        </Card>
      ) : (
        <>
          {notice !== null ? (
            <Alert
              type="success"
              showIcon
              closable
              title={notice}
              onClose={() => setNotice(null)}
            />
          ) : null}
          <div className="lp-detail-actions">
            <Space size={8} wrap>
              <Can button="builds.run">
                <Button
                  size="small"
                  type="primary"
                  onClick={() => {
                    setOpenRunId(null);
                    setRunTarget(true);
                  }}
                >
                  {t('builds.configs.run')}
                </Button>
              </Can>
              <Can button="builds.create">
                <Button size="small" onClick={() => setEditing(true)}>
                  {t('builds.configs.edit')}
                </Button>
              </Can>
              <Can button="builds.create">
                <Popconfirm
                  title={t('builds.configs.deleteOk')}
                  description={t('builds.configs.deleteConfirm')}
                  okText={t('builds.configs.deleteOk')}
                  cancelText={t('common.rethink')}
                  onConfirm={() => void onDelete()}
                >
                  <Button size="small" danger loading={busy === `config:${config.id}`}>
                    {t('builds.configs.deleteOk')}
                  </Button>
                </Popconfirm>
              </Can>
            </Space>
          </div>
          <Tabs
            className="lp-page-tabs"
            activeKey={props.section}
            onChange={(key) => props.onSection(buildConfigSectionOf(key))}
            destroyOnHidden
            items={[
              {
                key: 'runs',
                label: t('builds.section.runs'),
                children: (
                  <RunsPanel config={config} report={props.report} autoOpenRunId={openRunId} />
                ),
              },
              {
                key: 'hook',
                label: t('builds.hook.button'),
                children: <HookPanel config={config} report={props.report} />,
              },
              {
                key: 'release',
                label: t('builds.section.release'),
                children: (
                  <ReleasePanel
                    config={config}
                    report={props.report}
                    autoOpenBatchId={props.autoOpenReleaseId}
                  />
                ),
              },
            ]}
          />
        </>
      )}

      <RunModal
        target={runTarget ? config : null}
        starting={starting}
        push={push}
        onPushChange={setPush}
        onStart={() => void onStartRun()}
        onClose={() => setRunTarget(false)}
      />

      {editing && config !== null ? (
        <ConfigDrawer
          config={config}
          repositories={props.repositories}
          report={props.report}
          onClose={() => setEditing(false)}
          onSaved={onSaved}
        />
      ) : null}
    </>
  );
}
