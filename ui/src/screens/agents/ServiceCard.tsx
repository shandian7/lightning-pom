// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Empty, Modal, Space, Typography } from 'antd';
import type { Agent } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { ServiceFormDrawer } from './ServiceFormDrawer';
import { ConfirmServiceNameModal } from './serviceState';
import { serviceColumns } from './serviceColumns';
import { useServiceCard } from './useServiceCard';

/** The machine panel's constant-service card. Read is READ_AGENTS; every write is MANAGE_SERVICES. */
export function ServiceCard(props: { agent: Agent }) {
  const card = useServiceCard(props.agent);
  const {
    services,
    readFailures,
    loading,
    busyId,
    editing,
    logs,
    logsLoading,
    logsTarget,
    editWrite,
    load,
    run,
    openLogs,
  } = card;

  const columns = serviceColumns({
    busyId,
    run,
    onEdit: card.setEditing,
    onDelete: card.setDeleting,
    logsLoading,
    onOpenLogs: openLogs,
  });

  return (
    <Card
      title={t('services.title')}
      extra={
        <Space size={8}>
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void load()}
          >
            {t('common.refresh')}
          </Button>
          <Can action="MANAGE_SERVICES">
            <Button size="small" type="primary" onClick={() => card.setEditing('new')}>
              {t('services.new')}
            </Button>
          </Can>
        </Space>
      }
    >
      <InlineFailures
        failures={[readFailures.list, readFailures.logs]}
        onRetry={() => {
          void load();
          const service = logsTarget.current;
          if (service !== null && readFailures.logs !== undefined) {
            void openLogs(service);
          }
        }}
      />
      <ReadableTable
        tableId="agent-services"
        rowKey="id"
        size="small"
        pagination={false}
        columns={columns}
        reading={services}
        emptyText={<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('services.empty')} />}
        scroll={{ x: 620 }}
      />
      <ServiceFormDrawer
        open={editing !== null}
        service={editing === 'new' ? null : editing}
        writeFailure={editWrite.failure}
        onClearFailure={editWrite.clear}
        onClose={() => {
          editWrite.clear();
          card.setEditing(null);
        }}
        onSave={card.save}
      />
      <ConfirmServiceNameModal
        service={card.deleting}
        confirmName={card.confirmName}
        title={t('services.deleteTitle')}
        body={t('services.deleteConfirm', { name: card.deleting?.name ?? '' })}
        okText={t('common.delete')}
        onName={card.setConfirmName}
        onClose={() => {
          card.setDeleting(null);
          card.setConfirmName('');
        }}
        onConfirm={card.confirmDelete}
      />
      <ConfirmServiceNameModal
        service={card.clearing}
        confirmName={card.clearConfirm}
        title={t('services.clearLogs')}
        body={t('services.clearLogsConfirm', { name: card.clearing?.name ?? '' })}
        okText={t('services.clearLogs')}
        onName={card.setClearConfirm}
        onClose={() => {
          card.setClearing(null);
          card.setClearConfirm('');
        }}
        onConfirm={card.confirmClear}
      />
      <Modal
        open={logs !== null}
        title={
          logs === null ? t('services.logs') : t('services.logsOf', { name: logs.service.name })
        }
        width={760}
        onCancel={() => card.setLogs(null)}
        footer={
          logs === null ? null : (
            <Space>
              <Button onClick={() => void openLogs(logs.service)} loading={logsLoading}>
                {t('common.refresh')}
              </Button>
              <Can action="MANAGE_SERVICES">
                <Button
                  danger
                  onClick={() => {
                    card.setClearing(logs.service);
                    card.setClearConfirm('');
                    card.setLogs(null);
                  }}
                >
                  {t('services.clearLogs')}
                </Button>
              </Can>
            </Space>
          )
        }
      >
        {logs?.view.truncated ? (
          <Alert type="warning" showIcon title={t('services.logsTruncated')} />
        ) : null}
        <pre style={{ maxHeight: 420, overflow: 'auto', whiteSpace: 'pre-wrap' }}>
          {logs?.view.text || t('services.logsEmpty')}
        </pre>
        <Typography.Text type="secondary">
          {t('services.logsLines', { count: logs?.view.lines ?? 0 })}
        </Typography.Text>
      </Modal>
    </Card>
  );
}
