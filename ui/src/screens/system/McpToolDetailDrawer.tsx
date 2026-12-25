// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { StopOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Descriptions,
  Drawer,
  Flex,
  Popconfirm,
  Space,
  Tag,
  Typography,
} from 'antd';
import type { Failure, McpRiskClass, McpToolView } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { REVIEW_KEYS, RISK_KEYS, pretty, rawDefinition, statusColor } from './mcpToolModel';

export function McpToolDetailDrawer(props: {
  selected: McpToolView | null;
  selectedChanged: boolean;
  selectedWrite: boolean;
  busyToolId: string | null;
  writeFailure: Failure | null;
  onClose: () => void;
  onClearWriteFailure: () => void;
  review: (
    tool: McpToolView,
    decision: 'APPROVED' | 'BLOCKED',
    risk: McpRiskClass | null,
  ) => void | Promise<void>;
}) {
  const { selected, selectedChanged, selectedWrite, busyToolId } = props;
  return (
    <Drawer
      className="lp-mcp-drawer"
      title={selected?.toolName ?? t('mcp.tools.definition')}
      open={selected !== null}
      onClose={props.onClose}
      size={680}
      destroyOnHidden
    >
      {selected === null ? null : (
        <Flex vertical gap={16} className="lp-mcp-tool-detail">
          <InlineFailures failures={[props.writeFailure]} onRetry={props.onClearWriteFailure} />
          {!selected.present ? (
            <Alert type="warning" showIcon title={t('mcp.tools.missingBody')} />
          ) : null}
          {selectedChanged ? (
            <Alert type="warning" showIcon title={t('mcp.tools.changedBody')} />
          ) : selected.reviewStatus === 'PENDING' ? (
            <Alert type="info" showIcon title={t('mcp.tools.pendingBody')} />
          ) : null}
          {selectedWrite ? (
            <Alert type="warning" showIcon title={t('mcp.tools.writeUnavailable')} />
          ) : null}
          <Descriptions
            column={1}
            size="small"
            bordered
            items={[
              {
                label: t('mcp.tools.column.review'),
                children: (
                  <Space size={6} wrap>
                    <Tag color={statusColor(selected.reviewStatus)}>
                      {t(REVIEW_KEYS[selected.reviewStatus])}
                    </Tag>
                    {selected.riskClass ? t(RISK_KEYS[selected.riskClass]) : null}
                  </Space>
                ),
              },
              {
                label: t('mcp.tools.definitionSha'),
                children: <span className="lp-mcp-hash">{selected.definitionSha256}</span>,
              },
              {
                label: t('mcp.tools.approvedSha'),
                children: (
                  <span className="lp-mcp-hash">
                    {selected.approvedDefinitionSha256 ?? t('common.empty')}
                  </span>
                ),
              },
              { label: t('mcp.tools.lastSeen'), children: when(selected.lastSeenAtEpochMillis) },
              { label: t('mcp.tools.approvedAt'), children: when(selected.approvedAtEpochMillis) },
            ]}
          />

          <section className="lp-mcp-tool-section">
            <Typography.Text strong>{t('mcp.tools.description')}</Typography.Text>
            <Typography.Paragraph className="lp-mcp-description">
              {selected.description || t('common.empty')}
            </Typography.Paragraph>
          </section>
          <section className="lp-mcp-tool-section">
            <Typography.Text strong>{t('mcp.tools.annotations')}</Typography.Text>
            <pre className="lp-mcp-code">{pretty(selected.annotations)}</pre>
          </section>
          <section className="lp-mcp-tool-section">
            <Typography.Text strong>{t('mcp.tools.schema')}</Typography.Text>
            <pre className="lp-mcp-code">{pretty(selected.inputSchema)}</pre>
          </section>
          <section className="lp-mcp-tool-section">
            <Typography.Text strong>{t('mcp.tools.definition')}</Typography.Text>
            <pre className="lp-mcp-code">{pretty(rawDefinition(selected))}</pre>
          </section>
          <Space wrap>
            <Popconfirm
              title={t('mcp.tools.approve.confirmTitle')}
              description={t('mcp.tools.approve.confirmBody')}
              okText={t('mcp.tools.approve.confirmOk')}
              cancelText={t('common.cancel')}
              onConfirm={() => void props.review(selected, 'APPROVED', 'READ_ONLY')}
              disabled={!selected.present || selectedWrite}
            >
              <Button
                type="primary"
                disabled={!selected.present || selectedWrite}
                loading={busyToolId === selected.id}
              >
                {t(selectedChanged ? 'mcp.tools.reapprove' : 'mcp.tools.approve')}
              </Button>
            </Popconfirm>
            {selected.reviewStatus === 'BLOCKED' ? null : (
              <Popconfirm
                title={t('mcp.tools.block.confirmTitle')}
                description={t('mcp.tools.block.confirmBody')}
                okText={t('mcp.tools.block.confirmOk')}
                cancelText={t('common.cancel')}
                onConfirm={() => void props.review(selected, 'BLOCKED', null)}
              >
                <Button danger icon={<StopOutlined aria-hidden="true" />}>
                  {t('mcp.tools.block')}
                </Button>
              </Popconfirm>
            )}
          </Space>
          <Typography.Text type="secondary">{t('mcp.tools.approve.warningShort')}</Typography.Text>
        </Flex>
      )}
    </Drawer>
  );
}
