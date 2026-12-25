// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { CheckCircleOutlined, CloseCircleOutlined, LoadingOutlined } from '@ant-design/icons';
import { Collapse, Space, Typography } from 'antd';
import type { McpToolTraceEvent } from '../../api/api';
import { t, type MessageKey } from '../../i18n/i18n';
import './mcp-chat.css';

function statusLabel(status: string) {
  const known = new Set(['RUNNING', 'OK', 'ERROR', 'DENIED', 'CANCELLED', 'TIMEOUT']);
  return known.has(status) ? t(`ai.mcp.status.${status}` as MessageKey) : status;
}

function statusIcon(running: boolean, failed: boolean) {
  if (running) {
    return <LoadingOutlined aria-hidden />;
  }
  if (failed) {
    return <CloseCircleOutlined aria-hidden />;
  }
  return <CheckCircleOutlined aria-hidden />;
}

export function McpToolTrace(props: { tools: McpToolTraceEvent[] }) {
  if (props.tools.length === 0) return null;
  return (
    <section className="lp-mcp-tool-trace" aria-label={t('ai.mcp.toolTrace')}>
      <Collapse
        size="small"
        items={props.tools.map((tool) => {
          const running = tool.status === 'RUNNING';
          const failed =
            tool.isError === true || ['ERROR', 'DENIED', 'TIMEOUT'].includes(tool.status);
          return {
            key: tool.callId,
            label: (
              <Space size={6} wrap>
                {statusIcon(running, failed)}
                <Typography.Text strong>{tool.toolName}</Typography.Text>
                <Typography.Text type="secondary">{tool.serverName}</Typography.Text>
                <Typography.Text type={failed ? 'danger' : running ? 'secondary' : 'success'}>
                  {statusLabel(tool.status)}
                </Typography.Text>
              </Space>
            ),
            children: (
              <Space orientation="vertical" size={8} style={{ width: '100%' }}>
                {tool.argumentsMasked ? (
                  <div>
                    <Typography.Text type="secondary">{t('ai.mcp.arguments')}</Typography.Text>
                    <pre className="lp-ai-code lp-mcp-tool-code">{tool.argumentsMasked}</pre>
                  </div>
                ) : null}
                {tool.outputExcerptMasked ? (
                  <div>
                    <Typography.Text type="secondary">{t('ai.mcp.output')}</Typography.Text>
                    <pre className="lp-ai-code lp-mcp-tool-code">{tool.outputExcerptMasked}</pre>
                  </div>
                ) : null}
                {tool.durationMillis ? (
                  <Typography.Text type="secondary">
                    {t('ai.mcp.duration', { millis: tool.durationMillis })}
                  </Typography.Text>
                ) : null}
              </Space>
            ),
          };
        })}
      />
    </section>
  );
}
