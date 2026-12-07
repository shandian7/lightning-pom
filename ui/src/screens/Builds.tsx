import { BuildOutlined, ReloadOutlined } from '@ant-design/icons';
import { scrollToTop } from '../utils/scroll';
import { Alert, Button, Card, Col, Row, Space, Tabs, Typography } from 'antd';
import { useCallback, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  createBuildRepository,
  deleteBuildRepository,
  isFailure,
  listBuildConfigs,
  listBuildRepositories,
  repositoryUrl,
  type BuildConfigView,
  type BuildRepositoryView,
  type Failure,
  type Page,
} from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { InlineFailures } from '../components/InlineFailures';
import { escalatedFailure } from '../components/failurePolicy';
import { t } from '../i18n/i18n';
import { ReadStamp, useLiveRefresh } from '../hooks/useLiveRefresh';
import { useHashRoute } from '../hooks/useHashRoute';
import { BuildConfigDetail, buildConfigSectionOf } from './builds/BuildConfigDetail';
import { ScreenHead } from '../components/ScreenHead';
import { PieChart } from '../components/charts/HomeCharts';
import { ConfigSection, RepositorySection } from './builds/BuildsTables';
import { configColumns, repositoryColumns } from './builds/columns';
import { ConfigDrawer } from './builds/ConfigDrawer';
import {
  RepositoryDrawer,
  repositoryWriteRequest,
  type RepositoryForm,
} from './builds/RepositoryDrawer';

/**
 * The build console, split by object: the tenant's repository credentials on one tab, its build
 * configurations on the other. A configuration opens its own page (`#/builds/configs/<id>/<section>`),
 * where the run history, the webhook door and the release batches live.
 *
 * <p>The credential never comes back: the table shows the URL and the username, and a rotated credential is
 * a delete plus a create. The table sections, their columns and the drawers live in `builds/*`; what stays
 * here is the state, the reads and the write handlers every action funnels through.
 */
const BUILD_SECTIONS = ['configs', 'repositories'] as const;
type BuildSection = (typeof BUILD_SECTIONS)[number];

function buildSectionOf(value: string | undefined): BuildSection {
  return (BUILD_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as BuildSection)
    : 'configs';
}

export function BuildsScreen(props: { report: Reporter }) {
  const onReadFailure = props.report('build-list');
  const onWriteFailure = props.report('build-write');
  const { segments, navigate } = useHashRoute('builds');

  const [readFailures, setReadFailures] = useState<{
    configs?: Failure;
    repositories?: Failure;
  }>({});
  const [repositoryPage, setRepositoryPage] = useState<Page<BuildRepositoryView> | null>(null);
  const [configPage, setConfigPage] = useState<Page<BuildConfigView> | null>(null);
  const repositories = repositoryPage?.records ?? null;
  const configs = configPage?.records ?? null;
  const [repositoryPageNo, setRepositoryPageNo] = useState(1);
  const [repositoryPageSize, setRepositoryPageSize] = useState(DEFAULT_PAGE_SIZE);
  const [configPageNo, setConfigPageNo] = useState(1);
  const [configPageSize, setConfigPageSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [creatingConfig, setCreatingConfig] = useState(false);
  const [repositoryOpen, setRepositoryOpen] = useState(false);
  const [listEpoch, setListEpoch] = useState(0);

  const reload = useCallback(async () => {
    setLoading(true);
    const [repositoryAnswer, configAnswer] = await Promise.all([
      listBuildRepositories(repositoryPageNo, repositoryPageSize),
      listBuildConfigs(configPageNo, configPageSize),
    ]);
    const failures: { configs?: Failure; repositories?: Failure } = {};
    if (isFailure(repositoryAnswer)) {
      failures.repositories = repositoryAnswer;
    } else {
      setRepositoryPage(repositoryAnswer);
    }
    if (isFailure(configAnswer)) {
      failures.configs = configAnswer;
    } else {
      setConfigPage(configAnswer);
    }
    setReadFailures(failures);
    onReadFailure(escalatedFailure(Object.values(failures)));
    setLoading(false);
    return Object.keys(failures).length === 0;
  }, [
    onReadFailure,
    repositoryPageNo,
    repositoryPageSize,
    configPageNo,
    configPageSize,
    listEpoch,
  ]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload);

  const onCreateRepository = useCallback(
    async (values: RepositoryForm) => {
      const request = repositoryWriteRequest(values);
      setBusy('repository');
      const answer = await createBuildRepository(request);
      setBusy(null);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setNotice(t('builds.repositories.created', { url: repositoryUrl(answer) }));
      setRepositoryOpen(false);
      setListEpoch((value) => value + 1);
      void refresh();
    },
    [onWriteFailure, refresh],
  );

  const onDeleteRepository = useCallback(
    async (repository: BuildRepositoryView) => {
      setBusy(`repository:${repository.id}`);
      const answer = await deleteBuildRepository(repository.id);
      setBusy(null);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setNotice(t('builds.repositories.deleted', { url: repositoryUrl(repository) }));
      setListEpoch((value) => value + 1);
      void refresh();
    },
    [onWriteFailure, refresh],
  );

  const repositoryById = useMemo(
    () => new Map((repositories ?? []).map((repository) => [repository.id, repository])),
    [repositories],
  );

  const repositoryColumnsFor = useMemo(
    () => repositoryColumns({ busy, onDelete: (row) => void onDeleteRepository(row) }),
    [busy, onDeleteRepository],
  );

  const configColumnsFor = useMemo(
    () =>
      configColumns({
        busy,
        repositoryById,
        onOpen: (config) => {
          navigate(`configs/${config.id}/runs`);
          scrollToTop();
        },
      }),
    [busy, navigate, repositoryById],
  );

  const configTypeRows = useMemo(() => {
    const counts = new Map<string, number>();
    for (const config of configs ?? []) {
      counts.set(config.type, (counts.get(config.type) ?? 0) + 1);
    }
    return [...counts.entries()].map(([name, value]) => ({ name, value }));
  }, [configs]);

  const repositoryKindRows = useMemo(() => {
    const counts = new Map<string, number>();
    for (const repository of repositories ?? []) {
      counts.set(repository.kind, (counts.get(repository.kind) ?? 0) + 1);
    }
    return [...counts.entries()].map(([name, value]) => ({ name, value }));
  }, [repositories]);

  const section = buildSectionOf(segments[1]);
  const configId = section === 'configs' ? (segments[2] ?? null) : null;

  if (configId !== null) {
    const initialConfig = configs?.find((config) => config.id === configId) ?? null;
    return (
      <>
        <ScreenHead code="shell.code.builds" title="nav.builds" />
        <BuildConfigDetail
          configId={configId}
          initialConfig={initialConfig}
          section={buildConfigSectionOf(segments[3])}
          autoOpenRunId={segments[3] === 'runs' ? (segments[4] ?? null) : null}
          autoOpenReleaseId={segments[3] === 'release' ? (segments[4] ?? null) : null}
          repositories={repositories ?? []}
          onSection={(next) => {
            navigate(`configs/${configId}/${next}`, true);
            scrollToTop();
          }}
          onBack={() => {
            setListEpoch((value) => value + 1);
            navigate('configs');
            scrollToTop();
          }}
          onListChanged={() => {
            setListEpoch((value) => value + 1);
            void refresh();
          }}
          report={props.report}
        />
      </>
    );
  }

  return (
    <>
      <ScreenHead code="shell.code.builds" title="nav.builds" />
      <InlineFailures
        failures={[readFailures.configs, readFailures.repositories]}
        onRetry={() => void refresh()}
      />
      <Card title={t('builds.charts.title')}>
        <Row gutter={[16, 16]}>
          <Col xs={24} lg={12}>
            <PieChart rows={configTypeRows} ariaLabel={t('builds.charts.type')} height={220} />
          </Col>
          <Col xs={24} lg={12}>
            <PieChart
              rows={repositoryKindRows}
              ariaLabel={t('builds.charts.repository')}
              height={220}
            />
          </Col>
        </Row>
      </Card>

      <Card
        title={
          <Space size={8}>
            <BuildOutlined />
            {t('builds.title')}
          </Space>
        }
        extra={
          <Space size={8} wrap>
            <ReadStamp lastReadAt={lastReadAt} stale={stale} />
            <Button
              size="small"
              icon={<ReloadOutlined />}
              loading={loading}
              onClick={() => void refresh()}
            >
              {t('common.refresh')}
            </Button>
          </Space>
        }
      >
        {notice !== null ? (
          <Alert
            type="success"
            showIcon
            closable
            title={notice}
            style={{ marginBottom: 'var(--lp-space-3)' }}
            onClose={() => setNotice(null)}
          />
        ) : null}
        {loading && configs === null ? (
          <Typography.Text type="secondary">{t('builds.configs.loading')}</Typography.Text>
        ) : null}
        <Tabs
          className="lp-page-tabs"
          activeKey={section}
          onChange={(key) => {
            navigate(buildSectionOf(key), true);
            scrollToTop();
          }}
          items={[
            {
              key: 'configs',
              label: t('builds.configs.title'),
              children: (
                <ConfigSection
                  page={configPage}
                  columns={configColumnsFor}
                  hasRepositories={(repositories ?? []).length > 0}
                  onCreate={() => setCreatingConfig(true)}
                  onPage={(current, size) => {
                    setConfigPageNo(current);
                    setConfigPageSize(size);
                  }}
                />
              ),
            },
            {
              key: 'repositories',
              label: t('builds.repositories.title'),
              children: (
                <RepositorySection
                  page={repositoryPage}
                  columns={repositoryColumnsFor}
                  onCreate={() => setRepositoryOpen(true)}
                  onPage={(current, size) => {
                    setRepositoryPageNo(current);
                    setRepositoryPageSize(size);
                  }}
                />
              ),
            },
          ]}
        />
      </Card>

      <RepositoryDrawer
        open={repositoryOpen}
        busy={busy}
        onClose={() => setRepositoryOpen(false)}
        onCreate={(values) => void onCreateRepository(values)}
      />

      {creatingConfig ? (
        <ConfigDrawer
          config="new"
          repositories={repositories ?? []}
          report={props.report}
          onClose={() => setCreatingConfig(false)}
          onSaved={(saved) => {
            setNotice(t('builds.configs.created', { name: saved.name }));
            setCreatingConfig(false);
            setListEpoch((value) => value + 1);
            void refresh();
          }}
        />
      ) : null}
    </>
  );
}
