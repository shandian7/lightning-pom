import { Card, Tabs, Typography } from 'antd';
import type { Agent } from '../../../api/api';
import type { Reporter } from '../../../components/FailureAlert';
import { t } from '../../../i18n/i18n';
import { ContainersPane } from './ContainersPane';
import { ExecPane } from './ExecPane';
import { ImagesPane } from './ImagesPane';
import { LogsPane } from './LogsPane';
import { SimpleListsPane } from './SimpleListsPane';
import { SwarmPane } from './SwarmPane';

/**
 * The Docker console for one machine. Every pane talks to routes the backend slices already guard, so this
 * card invents no rules of its own: a machine without an engine answers 409 on the first read and the
 * operator reads that sentence where the table would be; an action that is not allowed to this account
 * answers 403 the same way. The tenant's registry credentials are not per machine - they are shared by
 * every machine - so they live on the 镜像仓库 page rather than as one more tab here.
 */
export function DockerCard(props: { agent: Agent; report: Reporter }) {
  const { agent } = props;
  return (
    <Card
      title={t('docker.title')}
      style={{ marginTop: 'var(--lp-space-4)' }}
      extra={
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {t('docker.subtitle')}
        </Typography.Text>
      }
    >
      <Tabs
        defaultActiveKey="containers"
        items={[
          {
            key: 'containers',
            label: t('docker.tab.containers'),
            children: <ContainersPane agent={agent} report={props.report} />,
          },
          {
            key: 'images',
            label: t('docker.tab.images'),
            children: <ImagesPane agent={agent} report={props.report} />,
          },
          {
            key: 'logs',
            label: t('docker.tab.logs'),
            children: <LogsPane agent={agent} report={props.report} />,
          },
          {
            key: 'exec',
            label: t('docker.tab.exec'),
            children: <ExecPane agent={agent} report={props.report} />,
          },
          {
            key: 'networks',
            label: t('docker.tab.networks'),
            children: <SimpleListsPane agent={agent} report={props.report} kind="networks" />,
          },
          {
            key: 'volumes',
            label: t('docker.tab.volumes'),
            children: <SimpleListsPane agent={agent} report={props.report} kind="volumes" />,
          },
          {
            key: 'swarm',
            label: t('docker.tab.swarm'),
            children: <SwarmPane agent={agent} report={props.report} />,
          },
        ]}
      />
    </Card>
  );
}
