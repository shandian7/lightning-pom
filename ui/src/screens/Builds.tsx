// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { BuildOutlined, ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Col, Row, Space, Tabs, Typography } from 'antd';
import { InlineFailures } from '../components/InlineFailures';
import { ScreenHead } from '../components/ScreenHead';
import { PieChart } from '../components/charts/HomeCharts';
import { useHashRoute } from '../hooks/useHashRoute';
import { ReadStamp } from '../hooks/useLiveRefresh';
import { t } from '../i18n/i18n';
import { scrollToTop } from '../utils/scroll';
import { BuildConfigDetail, buildConfigSectionOf } from './builds/BuildConfigDetail';
import { ConfigSection, RepositorySection } from './builds/BuildsTables';
import { ConfigDrawer } from './builds/ConfigDrawer';
import { RepositoryDrawer } from './builds/RepositoryDrawer';
import { useBuildsScreen } from './builds/useBuildsScreen';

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

export function BuildsScreen() {
  const { segments, navigate } = useHashRoute('builds');
  const builds = useBuildsScreen(navigate);
  const {
    readFailures,
    repositoryPage,
    configPage,
    repositories,
    configs,
    loading,
    notice,
    busy,
    refresh,
    lastReadAt,
    stale,
    configTypeRows,
    repositoryKindRows,
  } = builds;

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
            builds.listChanged();
            navigate('configs');
            scrollToTop();
          }}
          onListChanged={builds.listChanged}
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
            onClose={() => builds.setNotice(null)}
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
                  columns={builds.configColumnsFor}
                  hasRepositories={(repositories ?? []).length > 0}
                  onCreate={() => builds.setCreatingConfig(true)}
                  onPage={(current, size) => {
                    builds.setConfigPageNo(current);
                    builds.setConfigPageSize(size);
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
                  columns={builds.repositoryColumnsFor}
                  onCreate={() => builds.setRepositoryOpen(true)}
                  onPage={(current, size) => {
                    builds.setRepositoryPageNo(current);
                    builds.setRepositoryPageSize(size);
                  }}
                />
              ),
            },
          ]}
        />
      </Card>

      <RepositoryDrawer
        open={builds.repositoryOpen}
        busy={busy}
        onClose={() => builds.setRepositoryOpen(false)}
        onCreate={(values) => void builds.onCreateRepository(values)}
      />

      {builds.creatingConfig ? (
        <ConfigDrawer
          config="new"
          repositories={repositories ?? []}
          onClose={() => builds.setCreatingConfig(false)}
          onSaved={(saved) => {
            builds.setNotice(t('builds.configs.created', { name: saved.name }));
            builds.setCreatingConfig(false);
            builds.listChanged();
          }}
        />
      ) : null}
    </>
  );
}
