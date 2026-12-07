import { PlusOutlined, ReloadOutlined, SafetyCertificateOutlined } from '@ant-design/icons';
import { EnumTag } from '../components/EnumTag';
import { scrollToTop } from '../utils/scroll';
import {
  Button,
  Card,
  Descriptions,
  Drawer,
  Form,
  Input,
  Modal,
  Popconfirm,
  Select,
  Space,
  Tabs,
  Tag,
} from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import { FailureAlert, type Reporter } from '../components/FailureAlert';
import { ReadableTable } from '../components/ReadableTable';
import {
  createBackup,
  createCertificate,
  deleteBackup,
  deleteCertificate,
  isFailure,
  listBackups,
  listCertificates,
  restoreBackup,
  systemConfig,
  systemInfo,
  unreachableFailure,
  updateSystemConfig,
  type Failure,
  type SystemBackup,
  type SystemCertificate,
  type SystemInfo,
} from '../api/api';
import { when } from '../utils/time';
import { t } from '../i18n/i18n';
import { useHashRoute } from '../hooks/useHashRoute';
import { ScreenHead } from '../components/ScreenHead';

const SYSTEM_SECTIONS = ['backups', 'certificates', 'settings'] as const;
type SystemSection = (typeof SYSTEM_SECTIONS)[number];
type LoadKey = 'info' | 'config' | 'backups' | 'certificates';

/** A settled read is either its value or a Failure; a rejected read is the same fact as an unanswered call. */
function failureOf(result: PromiseSettledResult<unknown>): Failure {
  if (result.status === 'rejected') {
    return unreachableFailure(result.reason);
  }
  return isFailure(result.value)
    ? result.value
    : unreachableFailure(new Error('the control plane answered with an unexpected shape'));
}

function systemSectionOf(value: string | undefined): SystemSection {
  return (SYSTEM_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as SystemSection)
    : 'backups';
}

export function SystemScreen(props: { report: Reporter }) {
  const onFailure = props.report('system');
  const { segments, navigate } = useHashRoute('system');
  const tab = systemSectionOf(segments[1]);
  const selectTab = (next: string) => {
    navigate(systemSectionOf(next), true);
    scrollToTop();
  };
  // #/system/mcp and #/system/kb were the old addresses of the two screens that now live under the
  // "AI services" group; a stale bookmark or handover link should land on the new route. replaceState
  // writes no history entry, and the shell learns of it through the dispatched hashchange.
  useEffect(() => {
    const legacy = segments[1] === 'mcp' || segments[1] === 'kb' ? segments[1] : null;
    if (legacy !== null) {
      window.history.replaceState(null, '', `#/${legacy}`);
      window.dispatchEvent(new HashChangeEvent('hashchange'));
    }
  }, [segments]);
  const [info, setInfo] = useState<SystemInfo | null>(null);
  const [config, setConfig] = useState<Record<string, string>>({});
  const [backups, setBackups] = useState<SystemBackup[] | null>(null);
  const [certificates, setCertificates] = useState<SystemCertificate[] | null>(null);
  const [loadFailures, setLoadFailures] = useState<Partial<Record<LoadKey, Failure>>>({});
  const [busy, setBusy] = useState(false);
  const [certOpen, setCertOpen] = useState(false);
  const [configForm] = Form.useForm();
  const [certForm] = Form.useForm();

  const load = useCallback(async () => {
    const [i, c, b, certs] = await Promise.allSettled([
      systemInfo(),
      systemConfig(),
      listBackups(),
      listCertificates(),
    ]);
    const failures: Partial<Record<LoadKey, Failure>> = {};
    if (i.status === 'fulfilled' && !isFailure(i.value)) {
      setInfo(i.value);
    } else {
      failures.info = failureOf(i);
    }
    if (c.status === 'fulfilled' && !isFailure(c.value)) {
      setConfig(c.value);
      configForm.setFieldsValue(c.value);
    } else {
      failures.config = failureOf(c);
    }
    if (b.status === 'fulfilled' && !isFailure(b.value)) {
      setBackups(b.value);
    } else {
      failures.backups = failureOf(b);
    }
    if (certs.status === 'fulfilled' && !isFailure(certs.value)) {
      setCertificates(certs.value);
    } else {
      failures.certificates = failureOf(certs);
    }
    setLoadFailures(failures);
    if (Object.keys(failures).length === 0) {
      onFailure(null);
    }
  }, [configForm, onFailure]);

  const dismissLoadFailure = useCallback((key: LoadKey) => {
    setLoadFailures((current) => {
      if (!(key in current)) {
        return current;
      }
      const next = { ...current };
      delete next[key];
      return next;
    });
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const backup = useCallback(
    async (row: SystemBackup) => {
      setBusy(true);
      const answer = await deleteBackup(row.id);
      setBusy(false);
      if (answer !== true) {
        onFailure(answer);
        return;
      }
      void load();
    },
    [load, onFailure],
  );

  const restore = useCallback(
    async (row: SystemBackup) => {
      setBusy(true);
      const answer = await restoreBackup(row.id);
      setBusy(false);
      if (isFailure(answer)) {
        onFailure(answer);
        return;
      }
      onFailure(null);
      Modal.info({ title: t('system.restoreStaged'), content: t('system.restartRequired') });
      void load();
    },
    [load, onFailure],
  );

  const create = useCallback(async () => {
    setBusy(true);
    const answer = await createBackup(t('system.manualNote'));
    setBusy(false);
    if (isFailure(answer)) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    void load();
  }, [load, onFailure]);

  const cert = useCallback(async () => {
    const values = await certForm.validateFields();
    setBusy(true);
    const answer = await createCertificate(values);
    setBusy(false);
    if (isFailure(answer)) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    setCertOpen(false);
    certForm.resetFields();
    void load();
  }, [certForm, load, onFailure]);

  const removeCert = useCallback(
    async (row: SystemCertificate) => {
      setBusy(true);
      const answer = await deleteCertificate(row.id);
      setBusy(false);
      if (answer !== true) {
        onFailure(answer);
        return;
      }
      void load();
    },
    [load, onFailure],
  );

  const saveConfig = useCallback(async () => {
    const values = await configForm.validateFields();
    setBusy(true);
    const answer = await updateSystemConfig(values as Record<string, string>);
    setBusy(false);
    if (isFailure(answer)) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    void load();
  }, [configForm, load, onFailure]);

  const backupColumns: TableProps<SystemBackup>['columns'] = [
    {
      title: t('system.column.createdAt'),
      dataIndex: 'createdAtEpochMillis',
      render: (v: string) => when(v),
    },
    { title: t('system.column.size'), dataIndex: 'sizeBytes', render: (v: number) => `${v} B` },
    { title: t('system.column.sha'), dataIndex: 'sha256', ellipsis: true },
    {
      title: t('system.column.offsite'),
      dataIndex: 'offsite',
      render: (value: boolean) => (value ? <Tag color="blue">{t('system.backup.s3')}</Tag> : '—'),
    },
    {
      title: t('system.column.status'),
      dataIndex: 'status',
      render: (v: string) => (
        <EnumTag
          domain="systemComponentStatus"
          value={v}
          color={v === 'READY' ? 'green' : 'orange'}
        />
      ),
    },
    {
      title: t('system.column.actions'),
      key: 'actions',
      render: (_: unknown, row) => (
        <Space>
          {/* Restoring overwrites the live data and needs a restart; deleting a backup is unrecoverable. Both
              ask before they act. */}
          <Popconfirm
            title={t('system.confirm.restore')}
            okText={t('system.action.restore')}
            cancelText={t('common.rethink')}
            onConfirm={() => void restore(row)}
          >
            <Button size="small" disabled={busy || row.status !== 'READY'}>
              {t('system.action.restore')}
            </Button>
          </Popconfirm>
          <Popconfirm
            title={t('system.confirm.deleteBackup')}
            okText={t('system.action.delete')}
            cancelText={t('common.rethink')}
            onConfirm={() => void backup(row)}
          >
            <Button size="small" danger disabled={busy}>
              {t('system.action.delete')}
            </Button>
          </Popconfirm>
        </Space>
      ),
    },
  ];

  const certColumns: TableProps<SystemCertificate>['columns'] = [
    { title: t('system.column.name'), dataIndex: 'name' },
    { title: t('system.column.purpose'), dataIndex: 'purpose' },
    { title: t('system.column.notAfter'), dataIndex: 'notAfter', render: (v: string) => when(v) },
    {
      title: t('system.column.expiry'),
      dataIndex: 'expiry',
      render: (v: string) => (
        <Tag color={v === 'EXPIRED' ? 'red' : v === 'EXPIRING_SOON' ? 'orange' : 'green'}>{v}</Tag>
      ),
    },
    { title: t('system.column.fingerprint'), dataIndex: 'fingerprint', ellipsis: true },
    {
      title: t('system.column.actions'),
      key: 'actions',
      render: (_: unknown, row) => (
        // A deleted TLS or signing certificate can make the service unusable, so the row asks first.
        <Popconfirm
          title={t('system.confirm.deleteCert')}
          okText={t('system.action.delete')}
          cancelText={t('common.rethink')}
          onConfirm={() => void removeCert(row)}
        >
          <Button size="small" danger disabled={busy}>
            {t('system.action.delete')}
          </Button>
        </Popconfirm>
      ),
    },
  ];

  const backupFailure = loadFailures.backups;
  const certificateFailure = loadFailures.certificates;
  const settingsFailure = loadFailures.info ?? loadFailures.config;

  return (
    <>
      <ScreenHead code="shell.code.system" title="nav.system" />
      <Card
        title={
          <Space>
            <SafetyCertificateOutlined />
            {t('system.title')}
          </Space>
        }
        extra={
          <Button icon={<ReloadOutlined />} onClick={() => void load()}>
            {t('common.refresh')}
          </Button>
        }
      >
        <Tabs
          activeKey={tab}
          onChange={selectTab}
          items={[
            {
              key: 'backups',
              label: t('system.tab.backups'),
              children: (
                <Space orientation="vertical" size={8} style={{ width: '100%' }}>
                  {backupFailure ? (
                    <FailureAlert
                      failure={backupFailure}
                      onClose={() => dismissLoadFailure('backups')}
                      onRetry={() => void load()}
                      closable={false}
                    />
                  ) : null}
                  <Button
                    type="primary"
                    icon={<PlusOutlined />}
                    disabled={busy}
                    onClick={() => void create()}
                  >
                    {t('system.action.backup')}
                  </Button>
                  <ReadableTable
                    tableId="system-backups"
                    rowKey="id"
                    size="small"
                    reading={backups}
                    unreadText={
                      backupFailure ? t('system.backups.failed') : t('system.backups.unread')
                    }
                    emptyText={t('system.backups.empty')}
                    columns={backupColumns}
                    pagination={{
                      pageSize: 10,
                      showSizeChanger: true,
                      pageSizeOptions: [10, 20, 50, 100],
                      hideOnSinglePage: true,
                    }}
                    scroll={{ x: 830 }}
                  />
                </Space>
              ),
            },
            {
              key: 'certificates',
              label: t('system.tab.certificates'),
              children: (
                <Space orientation="vertical" size={8} style={{ width: '100%' }}>
                  {certificateFailure ? (
                    <FailureAlert
                      failure={certificateFailure}
                      onClose={() => dismissLoadFailure('certificates')}
                      onRetry={() => void load()}
                      closable={false}
                    />
                  ) : null}
                  <Button type="primary" icon={<PlusOutlined />} onClick={() => setCertOpen(true)}>
                    {t('system.action.addCertificate')}
                  </Button>
                  <ReadableTable
                    tableId="system-certificates"
                    rowKey="id"
                    size="small"
                    reading={certificates}
                    unreadText={
                      certificateFailure
                        ? t('system.certificates.failed')
                        : t('system.certificates.unread')
                    }
                    emptyText={t('system.certificates.empty')}
                    columns={certColumns}
                    pagination={{
                      pageSize: 10,
                      showSizeChanger: true,
                      pageSizeOptions: [10, 20, 50, 100],
                      hideOnSinglePage: true,
                    }}
                    scroll={{ x: 910 }}
                  />
                </Space>
              ),
            },
            {
              key: 'settings',
              label: t('system.tab.settings'),
              // The settings form owns a useForm instance created at the screen's top level; without
              // forceRender the pane only mounts when first opened and the instance reads as unconnected.
              forceRender: true,
              children: (
                <Space orientation="vertical" size={16} style={{ width: '100%' }}>
                  {settingsFailure ? (
                    <FailureAlert
                      failure={settingsFailure}
                      onClose={() => dismissLoadFailure(loadFailures.info ? 'info' : 'config')}
                      onRetry={() => void load()}
                      closable={false}
                    />
                  ) : null}
                  <Descriptions size="small" column={3}>
                    <Descriptions.Item label={t('system.info.version')}>
                      {info?.version ?? '—'}
                    </Descriptions.Item>
                    <Descriptions.Item label={t('system.info.database')}>
                      {info?.database ?? '—'}
                    </Descriptions.Item>
                    <Descriptions.Item label={t('system.info.instance')}>
                      {info?.instance ?? '—'}
                    </Descriptions.Item>
                  </Descriptions>
                  <Form form={configForm} layout="vertical" initialValues={config}>
                    <Form.Item name="site.name" label={t('system.config.siteName')}>
                      <Input maxLength={64} />
                    </Form.Item>
                    <Form.Item name="site.base-url" label={t('system.config.baseUrl')}>
                      <Input maxLength={512} />
                    </Form.Item>
                    <Button type="primary" loading={busy} onClick={() => void saveConfig()}>
                      {t('system.action.save')}
                    </Button>
                  </Form>
                </Space>
              ),
            },
          ]}
        />
      </Card>

      <Drawer
        title={t('system.action.addCertificate')}
        size={560}
        open={certOpen}
        forceRender
        onClose={() => setCertOpen(false)}
        extra={
          <Button type="primary" loading={busy} onClick={() => void cert()}>
            {t('system.action.save')}
          </Button>
        }
      >
        <Form form={certForm} layout="vertical">
          <Form.Item name="name" label={t('system.column.name')} rules={[{ required: true }]}>
            <Input maxLength={128} />
          </Form.Item>
          <Form.Item name="purpose" label={t('system.column.purpose')} rules={[{ required: true }]}>
            <Select options={['TLS', 'SIGNING'].map((value) => ({ value, label: value }))} />
          </Form.Item>
          <Form.Item
            name="certificatePem"
            label={t('system.certificate.pem')}
            rules={[{ required: true }]}
          >
            <Input.TextArea rows={6} />
          </Form.Item>
          <Form.Item
            name="privateKeyPem"
            label={t('system.certificate.key')}
            rules={[{ required: true }]}
          >
            <Input.TextArea rows={6} />
          </Form.Item>
        </Form>
      </Drawer>
    </>
  );
}
