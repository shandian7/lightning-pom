import { ApartmentOutlined, PlusOutlined } from '@ant-design/icons';
import { App as AntApp, Button, Form, Input, Modal, Popover, Select, Tooltip } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  createTenant,
  isFailure,
  listOwnTenants,
  readTenantSelfServe,
  selectTenant,
  unreachableFailure,
  type TenantOption,
  type TenantSelfServeView,
} from '../api/api';
import { t } from '../i18n/i18n';
import { tenantDisplayName } from './tenantName';
import type { Reporter } from './FailureAlert';

/** The caller's own memberships are a short list; one wide page keeps a pager out of the rail. */
const TENANT_PAGE_SIZE = 100;

/**
 * The tenant is global context, not one card among many: this switcher sits above the navigation in both
 * the rail and the phone drawer. Switching and creating are the same two writes the old tenant card owned;
 * what moved is the placement. The tenant list itself stays available in the organisation settings tab
 * for its ids and roles, but this control is the only place that changes the session's tenant.
 */
export function TenantSwitcher(props: {
  tenant: string;
  compact: boolean;
  report: Reporter;
  onTenantChanged: () => Promise<void>;
}) {
  const { modal } = AntApp.useApp();
  const onRead = props.report('tenant-switcher');
  const onWrite = props.report('tenant-switcher-write');
  const [tenants, setTenants] = useState<TenantOption[] | null>(null);
  const [selfServe, setSelfServe] = useState<TenantSelfServeView | null>(null);
  const [loading, setLoading] = useState(true);
  const [switching, setSwitching] = useState(false);
  const [createOpen, setCreateOpen] = useState(false);
  const [creating, setCreating] = useState(false);
  const [form] = Form.useForm<{ displayName: string }>();

  /** Silent refreshes (the popup opening) swap the list without putting a spinner on the select. */
  const reload = useCallback(
    async (options?: { silent?: boolean }) => {
      if (options?.silent !== true) {
        setLoading(true);
      }
      let answer: Awaited<ReturnType<typeof listOwnTenants>>;
      try {
        answer = await listOwnTenants(1, TENANT_PAGE_SIZE);
      } catch (error) {
        onRead(unreachableFailure(error));
        return;
      } finally {
        setLoading(false);
      }
      if (isFailure(answer)) {
        onRead(answer);
        return;
      }
      onRead(null);
      setTenants(answer.records);
      void readTenantSelfServe()
        .then((state) => {
          if (!isFailure(state)) {
            setSelfServe(state);
          }
        })
        .catch(() => {});
    },
    [onRead],
  );

  useEffect(() => {
    void reload();
  }, [reload]);

  const current = tenants?.find((option) => option.tenant === props.tenant);
  const currentLabel = current ? tenantDisplayName(current, t) : t('org.tenant.unnamed');
  const toOptionViews = (list: TenantOption[]) =>
    list.map((option) => ({
      value: option.tenant,
      label: tenantDisplayName(option, t),
      disabled: option.status === 'SUSPENDED',
    }));

  const options = toOptionViews(tenants ?? []);
  if (!options.some((option) => option.value === props.tenant)) {
    options.unshift({
      value: props.tenant,
      label: tenantDisplayName({ tenant: props.tenant, displayName: null }, t),
      disabled: false,
    });
  }

  const requestSwitch = (nextTenant: string) => {
    if (nextTenant === props.tenant) {
      return;
    }
    modal.confirm({
      title: t('org.tenant.switchConfirmTitle'),
      content: t('org.tenant.switchConfirmBody'),
      okText: t('org.tenant.switchOk'),
      cancelText: t('common.rethink'),
      onOk: async () => {
        setSwitching(true);
        let answer: Awaited<ReturnType<typeof selectTenant>>;
        try {
          answer = await selectTenant(nextTenant);
        } catch (error) {
          onWrite(unreachableFailure(error));
          return;
        } finally {
          setSwitching(false);
        }
        if (isFailure(answer)) {
          onWrite(answer);
          return;
        }
        onWrite(null);
        // The session id and the roles both changed on the server; App re-reads /session and remounts
        // every screen against the tenant the console now actually stands in.
        await props.onTenantChanged();
      },
    });
  };

  const submitCreate = async (values: { displayName: string }) => {
    setCreating(true);
    let answer: Awaited<ReturnType<typeof createTenant>>;
    try {
      answer = await createTenant(values.displayName);
    } catch (error) {
      onWrite(unreachableFailure(error));
      return;
    } finally {
      setCreating(false);
    }
    if (isFailure(answer)) {
      onWrite(answer);
      return;
    }
    onWrite(null);
    setCreateOpen(false);
    form.resetFields();
    void reload();
    modal.success({
      title: t('org.tenant.created', { tenant: answer.tenant }),
      content: t('org.tenant.createdBody'),
    });
  };

  // Typing in the picker searches the server rather than this page: a person holding roles in more
  // tenants than one page cannot switch to the hundred-and-first by scrolling. The list is short-circuited while
  // typing, then the search runs once per pause.
  const [search, setSearch] = useState('');
  const [hits, setHits] = useState<TenantOption[] | null>(null);
  useEffect(() => {
    const term = search.trim();
    if (!term) {
      setHits(null);
      return;
    }
    const timer = setTimeout(() => {
      void listOwnTenants(1, 50, term).then((page) => {
        if (!isFailure(page)) {
          setHits(page.records);
        }
      });
    }, 280);
    return () => clearTimeout(timer);
  }, [search]);

  const picker = (
    <div className="lp-tenant-picker">
      <Select
        size="small"
        className="lp-tenant-select"
        aria-label={t('org.tenant.title')}
        value={props.tenant}
        loading={loading || switching}
        showSearch
        filterOption={false}
        onSearch={setSearch}
        onChange={requestSwitch}
        onOpenChange={(open) => {
          // The tenant list changes rarely; refreshing while the popup opens keeps a stale list from
          // ever being seen, without a permanent refresh button competing in the rail.
          if (open) void reload({ silent: true });
        }}
        options={hits ? toOptionViews(hits) : options}
        popupMatchSelectWidth={false}
      />
      <Tooltip
        title={selfServe?.blocked ? t('org.tenant.selfServeBlocked') : t('org.tenant.create')}
      >
        <Button
          size="small"
          type="text"
          aria-label={t('org.tenant.create')}
          icon={<PlusOutlined />}
          disabled={selfServe?.blocked ?? false}
          onClick={() => setCreateOpen(true)}
        />
      </Tooltip>
    </div>
  );

  const createDialog = (
    <Modal
      open={createOpen}
      title={t('org.tenant.createTitle')}
      okText={t('org.tenant.create')}
      cancelText={t('common.rethink')}
      confirmLoading={creating}
      onOk={() => form.submit()}
      onCancel={() => {
        setCreateOpen(false);
        form.resetFields();
      }}
    >
      <Form form={form} layout="vertical" onFinish={submitCreate} disabled={creating}>
        <Form.Item
          name="displayName"
          label={t('common.name')}
          rules={[{ required: true, message: t('org.tenant.needDisplayName') }]}
        >
          <Input placeholder={t('org.tenant.displayName')} />
        </Form.Item>
      </Form>
    </Modal>
  );

  if (props.compact) {
    return (
      <>
        <Popover
          content={<div className="lp-tenant-popover">{picker}</div>}
          title={currentLabel}
          trigger="click"
          placement="rightTop"
        >
          <Button
            type="text"
            className="lp-tenant-compact"
            // The icon-only rail still has to say which tenant it stands in: the name used to live only
            // in the popover's title, one click away from the operator looking at a collapsed sidebar.
            aria-label={t('org.tenant.currentName', { name: currentLabel })}
            title={currentLabel}
            icon={<ApartmentOutlined />}
          />
        </Popover>
        {createDialog}
      </>
    );
  }

  return (
    <div className="lp-tenant-switcher">
      <div className="lp-tenant-label">{t('org.tenant.title')}</div>
      {picker}
      {createDialog}
    </div>
  );
}
