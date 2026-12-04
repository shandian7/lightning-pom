import { ArrowLeftOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Descriptions,
  Flex,
  Popconfirm,
  Space,
  Spin,
  Tabs,
  Tag,
  Typography,
} from 'antd';
import { lazy, Suspense, useEffect, useRef, useState } from 'react';
import {
  deleteAsset,
  isFailure,
  probeAsset,
  readAsset,
  resetAssetHostKey,
  updateAsset,
  type AssetView,
  type Failure,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { Can, usePermissions } from '../../permissions/PermissionProvider';
import { AssetFilesScreen } from '../AssetFiles';
import { AssetDrawer, assetWriteRequest, type AssetForm } from './AssetDrawer';

const TerminalPanel = lazy(() =>
  import('./TerminalPanel').then((module) => ({ default: module.TerminalPanel })),
);

export const ASSET_SECTIONS = ['connection', 'terminal', 'files'] as const;
export type AssetSection = (typeof ASSET_SECTIONS)[number];

export function assetSectionOf(value: string | undefined): AssetSection {
  return (ASSET_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as AssetSection)
    : 'connection';
}

/**
 * One SSH asset as its own page. The roster used to carry the probe, the host-key reset, the edit and the
 * delete as row buttons, and the terminal and the file manager as overlays and a full-page branch; the tab
 * bar is the split between what the connection is and the two things an operator does through it. The
 * section is a hash segment (`#/assets/<id>/files`), so a hand-over link opens the same tab.
 */
export function AssetDetail(props: {
  assetId: string;
  initialAsset: AssetView | null;
  section: AssetSection;
  onSection: (next: AssetSection) => void;
  onBack: () => void;
  onListChanged: () => void;
  report: Reporter;
}) {
  const onRead = props.report('asset-detail');
  const permissions = usePermissions();
  const [asset, setAsset] = useState<AssetView | null>(() =>
    props.initialAsset !== null && props.initialAsset.id === props.assetId
      ? props.initialAsset
      : null,
  );
  const [loading, setLoading] = useState(asset === null);
  const [readFailures, setReadFailures] = useState<{ asset?: Failure }>({});
  const [readEpoch, setReadEpoch] = useState(0);
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [editing, setEditing] = useState(false);
  const attempted = useRef<string | null>(null);

  // The list already holds the row when the operator clicked it. A direct link has no row, so it reads the
  // one asset; either way an updated list can hand a newer copy of the same asset.
  useEffect(() => {
    if (props.initialAsset !== null && props.initialAsset.id === props.assetId) {
      setAsset(props.initialAsset);
      setLoading(false);
    }
  }, [props.assetId, props.initialAsset]);

  useEffect(() => {
    if (asset !== null && asset.id === props.assetId) {
      setLoading(false);
      return;
    }
    // One read per id. A failed read is an answer too; without this guard the null it leaves behind is a
    // dependency change that would ask the same unreadable id again forever.
    if (attempted.current === props.assetId) {
      return;
    }
    attempted.current = props.assetId;
    let live = true;
    setLoading(true);
    void readAsset(props.assetId).then((answer) => {
      if (!live) {
        return;
      }
      setLoading(false);
      if (isFailure(answer)) {
        setReadFailures({ asset: answer });
        // The page keeps its own copy of the refusal; only a shell decision goes further.
        onRead(escalatedFailure([answer]));
        setAsset(null);
        return;
      }
      setReadFailures({});
      onRead(null);
      setAsset(answer);
    });
    return () => {
      live = false;
    };
  }, [asset, onRead, props.assetId, readEpoch]);

  // A retry is the same read, asked again: the one-per-id guard is what a retry has to lift.
  const retryRead = () => {
    attempted.current = null;
    setReadEpoch((value) => value + 1);
  };

  const onProbe = async () => {
    if (asset === null) {
      return;
    }
    setBusy(`probe:${asset.id}`);
    const answer = await probeAsset(asset.id);
    setBusy(null);
    if (isFailure(answer)) {
      onRead(answer);
      return;
    }
    onRead(null);
    setNotice(
      t(answer.pinnedNow ? 'assets.probePinned' : 'assets.probeMatched', {
        fingerprint: answer.hostKeyFingerprint,
      }),
    );
    setAsset({ ...asset, hostKeyFingerprint: answer.hostKeyFingerprint });
    props.onListChanged();
  };

  const onReset = async () => {
    if (asset === null) {
      return;
    }
    setBusy(`reset:${asset.id}`);
    const answer = await resetAssetHostKey(asset.id);
    setBusy(null);
    if (answer !== true) {
      onRead(answer);
      return;
    }
    onRead(null);
    setNotice(t('assets.resetDone'));
    setAsset({ ...asset, hostKeyFingerprint: null });
    props.onListChanged();
  };

  const onSave = async (values: AssetForm) => {
    if (asset === null) {
      return;
    }
    setBusy('save');
    const answer = await updateAsset(asset.id, assetWriteRequest(values));
    setBusy(null);
    if (isFailure(answer)) {
      onRead(answer);
      return;
    }
    onRead(null);
    setNotice(t('assets.updated', { name: answer.name }));
    setAsset(answer);
    setEditing(false);
    props.onListChanged();
  };

  const onDelete = async () => {
    if (asset === null) {
      return;
    }
    setBusy(`delete:${asset.id}`);
    const answer = await deleteAsset(asset.id);
    setBusy(null);
    if (answer !== true) {
      onRead(answer);
      return;
    }
    onRead(null);
    props.onListChanged();
    props.onBack();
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
          {t('assets.detail.back')}
        </Button>
        {asset !== null ? (
          <Flex vertical gap={4}>
            <Typography.Title level={2} className="lp-detail-title">
              {asset.name}
            </Typography.Title>
            <Space size={10} wrap className="lp-detail-meta">
              <Typography.Text code>
                {asset.username}@{asset.host}:{asset.port}
              </Typography.Text>
              {asset.hostKeyFingerprint === null ? (
                <Tag>{t('assets.fingerprint.unpinned')}</Tag>
              ) : (
                <Tag color="green">{t('assets.fingerprint.pinned')}</Tag>
              )}
            </Space>
          </Flex>
        ) : null}
      </div>

      <InlineFailures failures={[readFailures.asset]} onRetry={retryRead} />

      {loading ? (
        <Card>
          <Spin description={t('assets.loading')} />
        </Card>
      ) : asset === null ? (
        <Card>
          <Typography.Text type="secondary">{t('assets.detail.unread')}</Typography.Text>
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
          <Tabs
            className="lp-page-tabs"
            activeKey={props.section}
            onChange={(key) => props.onSection(assetSectionOf(key))}
            destroyOnHidden
            items={[
              {
                key: 'connection',
                label: t('assets.section.connection'),
                children: (
                  <Card
                    title={t('assets.section.connection')}
                    extra={
                      <Space size={8} wrap>
                        <Can button="assets.create">
                          <Button
                            size="small"
                            loading={busy === `probe:${asset.id}`}
                            onClick={() => void onProbe()}
                          >
                            {t('assets.probe')}
                          </Button>
                        </Can>
                        <Can button="assets.create">
                          <Popconfirm
                            title={t('assets.resetConfirmTitle')}
                            description={t('assets.resetConfirmBody')}
                            okText={t('assets.resetOk')}
                            cancelText={t('common.rethink')}
                            okButtonProps={{ danger: true }}
                            onConfirm={() => void onReset()}
                          >
                            <Button
                              size="small"
                              disabled={asset.hostKeyFingerprint === null}
                              loading={busy === `reset:${asset.id}`}
                            >
                              {t('assets.resetHostKey')}
                            </Button>
                          </Popconfirm>
                        </Can>
                        <Can button="assets.create">
                          <Button size="small" onClick={() => setEditing(true)}>
                            {t('assets.edit')}
                          </Button>
                        </Can>
                        <Can button="assets.create">
                          <Popconfirm
                            title={t('assets.deleteConfirmTitle')}
                            description={t('assets.deleteConfirmBody')}
                            okText={t('assets.deleteOk')}
                            cancelText={t('common.rethink')}
                            okButtonProps={{ danger: true }}
                            onConfirm={() => void onDelete()}
                          >
                            <Button size="small" danger loading={busy === `delete:${asset.id}`}>
                              {t('assets.deleteOk')}
                            </Button>
                          </Popconfirm>
                        </Can>
                      </Space>
                    }
                  >
                    <Descriptions column={{ xs: 1, sm: 2 }} size="small">
                      <Descriptions.Item label={t('assets.name')}>{asset.name}</Descriptions.Item>
                      <Descriptions.Item label={t('assets.address')}>
                        <Typography.Text code>
                          {asset.host}:{asset.port}
                        </Typography.Text>
                      </Descriptions.Item>
                      <Descriptions.Item label={t('assets.username')}>
                        {asset.username}
                      </Descriptions.Item>
                      <Descriptions.Item label={t('assets.authType')}>
                        <Tag variant="filled">
                          {t(
                            asset.authType === 'PASSWORD'
                              ? 'assets.auth.password'
                              : 'assets.auth.key',
                          )}
                        </Tag>
                      </Descriptions.Item>
                      <Descriptions.Item label={t('assets.fingerprint')}>
                        {asset.hostKeyFingerprint === null ? (
                          <Tag>{t('assets.fingerprint.unpinned')}</Tag>
                        ) : (
                          <Space size={4} wrap>
                            <Tag color="green">{t('assets.fingerprint.pinned')}</Tag>
                            <Typography.Text code copyable={{ text: asset.hostKeyFingerprint }}>
                              {asset.hostKeyFingerprint}
                            </Typography.Text>
                          </Space>
                        )}
                      </Descriptions.Item>
                      <Descriptions.Item label={t('assets.remark')}>
                        {asset.remark ?? '—'}
                      </Descriptions.Item>
                    </Descriptions>
                  </Card>
                ),
              },
              // The two work tabs are gated by their own button codes: a role without READ_FILES has no
              // business seeing a file manager, and one without OPEN_TERMINAL no terminal. Backend still guards.
              ...(permissions.canButton('assets.terminal')
                ? [
                    {
                      key: 'terminal',
                      label: t('assets.section.terminal'),
                      children: (
                        <Suspense fallback={<Spin description={t('app.loadingScreen')} />}>
                          <TerminalPanel
                            asset={asset}
                            canProbe={permissions.canButton('assets.create')}
                            onProbe={onProbe}
                            onOpenConnection={() => props.onSection('connection')}
                          />
                        </Suspense>
                      ),
                    },
                  ]
                : []),
              ...(permissions.canButton('assets.files')
                ? [
                    {
                      key: 'files',
                      label: t('assets.section.files'),
                      children: <AssetFilesScreen asset={asset} report={props.report} />,
                    },
                  ]
                : []),
            ]}
          />
        </>
      )}

      <AssetDrawer
        editing={editing ? asset : null}
        busy={busy}
        onClose={() => setEditing(false)}
        onSave={(values) => void onSave(values)}
      />
    </>
  );
}
