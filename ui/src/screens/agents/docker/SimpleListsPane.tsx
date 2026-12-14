import { ReadableTable } from '../../../components/ReadableTable';
import { ReloadOutlined } from '@ant-design/icons';
import { Button, Space } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  isFailure,
  listNetworks,
  listVolumes,
  type Agent,
  type NetworkView,
  type VolumeView,
} from '../../../api/api';
import { EnumTag } from '../../../components/EnumTag';
import type { Reporter } from '../../../components/FailureAlert';
import { IdentifierText } from '../../../components/IdentifierText';
import { InlineFailures } from '../../../components/InlineFailures';
import { escalatedFailure } from '../../../components/failurePolicy';
import { TruncationNotice } from '../../../components/TruncationNotice';
import { t } from '../../../i18n/i18n';
import { useReadFailure } from '../../../hooks/useReadFailure';

/**
 * The two read-only Docker lists. Neither has a write route on the control plane - the backend slice offered
 * reads, and the console shows them as reads. Networks and volumes differ in shape (a volume has a
 * mountpoint, a network a scope), so each kind carries its own columns over one shared loader.
 */
export function SimpleListsPane(props: {
  agent: Agent;
  report: Reporter;
  kind: 'networks' | 'volumes';
}) {
  const { agent, kind } = props;
  // The reporter is a fresh closure each render; the ref keeps the read callback from looping on it.
  const readReporter = useRef(props.report(`docker.${kind}`));
  readReporter.current = props.report(`docker.${kind}`);
  const [readFailure, setReadFailure] = useReadFailure();
  const [networks, setNetworks] = useState<NetworkView[] | null>(null);
  const [volumes, setVolumes] = useState<VolumeView[] | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [truncated, setTruncated] = useState(false);

  const reload = useCallback(async () => {
    if (kind === 'networks') {
      const answered = await listNetworks(agent.id);
      setLoaded(true);
      if (isFailure(answered)) {
        setReadFailure(answered);
        readReporter.current(escalatedFailure([answered]));
        return false;
      }
      readReporter.current(null);
      setReadFailure(null);
      setNetworks(answered.rows);
      setTruncated(answered.truncated);
      return true;
    }
    const answered = await listVolumes(agent.id);
    setLoaded(true);
    if (isFailure(answered)) {
      setReadFailure(answered);
      readReporter.current(escalatedFailure([answered]));
      return false;
    }
    readReporter.current(null);
    setReadFailure(null);
    setVolumes(answered.rows);
    setTruncated(answered.truncated);
    return true;
  }, [agent.id, kind, setReadFailure]);

  useEffect(() => {
    setNetworks(null);
    setVolumes(null);
    setLoaded(false);
    void reload();
  }, [reload]);

  const networkColumns: TableProps<NetworkView>['columns'] = [
    { title: t('docker.networks.name'), dataIndex: 'name', ellipsis: true },
    { title: t('docker.networks.driver'), dataIndex: 'driver', width: 140 },
    {
      title: t('docker.networks.scope'),
      dataIndex: 'scope',
      width: 120,
      render: (scope: string) => <EnumTag domain="networkScope" value={scope} />,
    },
    {
      title: t('common.id'),
      dataIndex: 'id',
      ellipsis: true,
      render: (id: string) => <IdentifierText id={id} copyable />,
    },
  ];

  const volumeColumns: TableProps<VolumeView>['columns'] = [
    { title: t('docker.volumes.name'), dataIndex: 'name', ellipsis: true },
    { title: t('docker.networks.driver'), dataIndex: 'driver', width: 140 },
    { title: t('docker.volumes.mountpoint'), dataIndex: 'mountpoint', ellipsis: true },
  ];

  const loading = !loaded;

  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      <Space size={8}>
        <Button size="small" icon={<ReloadOutlined />} onClick={() => void reload()}>
          {t('common.refresh')}
        </Button>
        <TruncationNotice truncated={truncated} />
      </Space>
      <InlineFailures failures={[readFailure]} onRetry={() => void reload()} />
      {kind === 'networks' ? (
        <ReadableTable
          tableId="docker-networks"
          rowKey="id"
          size="small"
          pagination={false}
          loading={loading}
          columns={networkColumns}
          reading={networks ?? null}
          scroll={{ x: 580 }}
          emptyText={t('docker.networks.empty')}
        />
      ) : (
        <ReadableTable
          tableId="docker-volumes"
          rowKey="name"
          size="small"
          pagination={false}
          loading={loading}
          columns={volumeColumns}
          reading={volumes ?? null}
          scroll={{ x: 520 }}
          emptyText={t('docker.volumes.empty')}
        />
      )}
    </Space>
  );
}
