import { CloudServerOutlined, ReloadOutlined } from '@ant-design/icons';
import { scrollToTop } from '../utils/scroll';
import { Alert, Button, Card, Col, Flex, Row, Space, Tag, Typography } from 'antd';
import { ReadableTable } from '../components/ReadableTable';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  createAsset,
  isFailure,
  listAssets,
  type AssetAuthType,
  type AssetView,
  type Failure,
  type Page,
} from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { InlineFailures } from '../components/InlineFailures';
import { escalatedFailure } from '../components/failurePolicy';
import { PageBar } from '../components/PageBar';
import { AssetDrawer, assetWriteRequest, type AssetForm } from './assets/AssetDrawer';
import { AssetDetail, assetSectionOf } from './assets/AssetDetail';
import { ScreenHead } from '../components/ScreenHead';
import { PieChart } from '../components/charts/HomeCharts';
import { TruncationNotice } from '../components/TruncationNotice';
import { t } from '../i18n/i18n';
import { Can } from '../permissions/PermissionProvider';
import { useHashRoute } from '../hooks/useHashRoute';

/**
 * The SSH asset roster, and the door into one asset's own page.
 *
 * <p>Credentials enter through the drawer and never come back - every read on this screen renders
 * {@link AssetView}, which has no field for one. The probe is the only route that touches the host, and its
 * first success is what pins the host key. Reset is a separate, confirmed action because it is the one way
 * to accept a new key. Both live on the asset page's 连接与主机键 tab, next to the connection they act on.
 */
export function AssetsScreen(props: { report: Reporter }) {
  const onRead = props.report('assets');
  const onWrite = props.report('asset-write');
  const { segments, navigate } = useHashRoute('assets');
  const [assets, setAssets] = useState<Page<AssetView> | null>(null);
  const [readFailures, setReadFailures] = useState<{ list?: Failure }>({});
  const [loading, setLoading] = useState(true);
  const [creating, setCreating] = useState(false);
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [listEpoch, setListEpoch] = useState(0);

  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listAssets(pageNo, pageSize);
    const failures: { list?: Failure } = {};
    if (isFailure(answer)) {
      failures.list = answer;
    } else {
      setAssets(answer);
    }
    setReadFailures(failures);
    // Only a shell decision (sign-out, reconnect, password rotation) still travels beyond the list.
    onRead(escalatedFailure(Object.values(failures)));
    setLoading(false);
    return !isFailure(answer);
  }, [onRead, pageNo, pageSize, listEpoch]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const onCreate = useCallback(() => setCreating(true), []);
  const close = useCallback(() => setCreating(false), []);

  const onSave = useCallback(
    async (values: AssetForm) => {
      setBusy('save');
      const answer = await createAsset(assetWriteRequest(values));
      setBusy(null);
      if (isFailure(answer)) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      setNotice(t('assets.created', { name: answer.name }));
      close();
      setListEpoch((value) => value + 1);
      void reload();
    },
    [close, onWrite, reload],
  );

  const columns: TableProps<AssetView>['columns'] = useMemo(
    () => [
      { title: t('assets.name'), dataIndex: 'name', key: 'name' },
      {
        title: t('assets.address'),
        key: 'address',
        render: (_: unknown, asset: AssetView) => (
          <Typography.Text code>
            {asset.host}:{asset.port}
          </Typography.Text>
        ),
      },
      { title: t('assets.username'), dataIndex: 'username', key: 'username' },
      {
        title: t('assets.authType'),
        dataIndex: 'authType',
        key: 'authType',
        render: (value: AssetAuthType) => (
          <Tag variant="filled">
            {t(value === 'PASSWORD' ? 'assets.auth.password' : 'assets.auth.key')}
          </Tag>
        ),
      },
      {
        title: t('assets.fingerprint'),
        key: 'fingerprint',
        render: (_: unknown, asset: AssetView) =>
          asset.hostKeyFingerprint === null ? (
            <Tag>{t('assets.fingerprint.unpinned')}</Tag>
          ) : (
            <Space size={4} wrap>
              <Tag color="green">{t('assets.fingerprint.pinned')}</Tag>
              <Typography.Text code copyable={{ text: asset.hostKeyFingerprint }}>
                {asset.hostKeyFingerprint}
              </Typography.Text>
            </Space>
          ),
      },
      {
        title: t('assets.remark'),
        dataIndex: 'remark',
        key: 'remark',
        render: (value: string | null) => value ?? '',
      },
      {
        title: t('common.actions'),
        key: 'open',
        width: 110,
        render: (_: unknown, asset: AssetView) => (
          <Button
            size="small"
            onClick={() => {
              navigate(`${asset.id}/connection`);
              scrollToTop();
            }}
          >
            {t('assets.open')}
          </Button>
        ),
      },
    ],
    [navigate],
  );

  const authRows = useMemo(() => {
    const counts = new Map<string, number>();
    for (const asset of assets?.records ?? []) {
      const key = t(asset.authType === 'PASSWORD' ? 'assets.auth.password' : 'assets.auth.key');
      counts.set(key, (counts.get(key) ?? 0) + 1);
    }
    return [...counts.entries()].map(([name, value]) => ({ name, value }));
  }, [assets]);

  const fingerprintRows = useMemo(() => {
    const records = assets?.records ?? [];
    return [
      {
        name: t('assets.fingerprint.pinned'),
        value: records.filter((row) => row.hostKeyFingerprint !== null).length,
      },
      {
        name: t('assets.fingerprint.unpinned'),
        value: records.filter((row) => row.hostKeyFingerprint === null).length,
      },
    ].filter((row) => row.value > 0);
  }, [assets]);

  const detailId = segments[1] ?? null;
  if (detailId !== null) {
    const initialAsset = assets?.records.find((asset) => asset.id === detailId) ?? null;
    return (
      <>
        <ScreenHead code="shell.code.assets" title="nav.assets" />
        <AssetDetail
          assetId={detailId}
          initialAsset={initialAsset}
          section={assetSectionOf(segments[2])}
          onSection={(next) => {
            navigate(`${detailId}/${next}`, true);
            scrollToTop();
          }}
          onBack={() => {
            setListEpoch((value) => value + 1);
            navigate('');
            scrollToTop();
          }}
          onListChanged={() => {
            setListEpoch((value) => value + 1);
            void reload();
          }}
          report={props.report}
        />
      </>
    );
  }

  return (
    <>
      <ScreenHead code="shell.code.assets" title="nav.assets" />
      <Card title={t('assets.charts.title')}>
        {/* The two pies count the page on screen, not the whole tenant; say so when the page is a slice. */}
        <TruncationNotice
          truncated={assets !== null && assets.total > assets.records.length}
          shown={assets?.records.length}
          total={assets?.total}
        />
        <Row gutter={[16, 16]}>
          <Col xs={24} lg={12}>
            <PieChart rows={authRows} ariaLabel={t('assets.charts.auth')} height={220} />
          </Col>
          <Col xs={24} lg={12}>
            <PieChart
              rows={fingerprintRows}
              ariaLabel={t('assets.charts.fingerprint')}
              height={220}
            />
          </Col>
        </Row>
      </Card>

      <Card
        title={
          <Space size={8}>
            <CloudServerOutlined />
            {t('assets.title')}
          </Space>
        }
        extra={
          <Space size={8} wrap>
            <Button
              size="small"
              icon={<ReloadOutlined />}
              loading={loading}
              onClick={() => void reload()}
            >
              {t('common.refresh')}
            </Button>
            <Can button="assets.create">
              <Button size="small" type="primary" onClick={onCreate}>
                {t('assets.create')}
              </Button>
            </Can>
          </Space>
        }
      >
        <Flex vertical gap={12}>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
            {t('assets.explainer')}
          </Typography.Paragraph>
          {notice !== null ? (
            <Alert
              type="success"
              showIcon
              closable
              title={notice}
              onClose={() => setNotice(null)}
            />
          ) : null}
          <InlineFailures failures={[readFailures.list]} onRetry={() => void reload()} />
          <ReadableTable<AssetView>
            tableId="assets"
            tableLabelKey="nav.assets"
            rowKey="id"
            size="small"
            pagination={false}
            columns={columns}
            loading={loading && assets === null}
            reading={assets?.records ?? null}
            scroll={{ x: 960 }}
            unreadText={t('assets.unread')}
            emptyText={t('assets.empty')}
            toolbarExtra={
              <PageBar
                page={assets}
                marginTop={0}
                onChange={(current, size) => {
                  setPageNo(current);
                  setPageSize(size);
                }}
              />
            }
          />
        </Flex>
      </Card>

      <AssetDrawer
        editing={creating ? 'new' : null}
        busy={busy}
        onClose={close}
        onSave={(values) => void onSave(values)}
      />
    </>
  );
}
