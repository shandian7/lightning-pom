// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Flex } from 'antd';
import type { McpServerView } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { McpServerToolsDrawer } from './McpServerToolsDrawer';
import { McpServerEditorDrawer } from './McpServerEditorDrawer';
import { McpServerToolbar } from './McpServerToolbar';
import { useMcpServers } from './useMcpServers';
import './mcpServers.css';

export function McpServersCard() {
  const servers = useMcpServers();
  const { read, editorOpen, writeFailure } = servers;

  return (
    <Flex vertical gap={8} style={{ width: '100%', minWidth: 0 }}>
      <InlineFailures
        failures={[servers.readFailure, editorOpen ? null : writeFailure]}
        onRetry={() => void read.reload()}
      />
      <McpServerToolbar
        searchInput={servers.searchInput}
        onSearchInput={servers.onSearchInput}
        onSearch={servers.onSearch}
        enabledFilter={servers.enabledFilter}
        onEnabledFilter={servers.onEnabledFilter}
        onRefresh={() => void read.reload()}
        onCreate={servers.openCreate}
      />

      <ReadableTable<McpServerView>
        tableId="mcp-servers"
        rowKey="id"
        size="small"
        loading={read.loading}
        reading={read.page?.records ?? null}
        unreadText={t('mcp.servers.unread')}
        emptyText={
          servers.query !== '' || servers.enabledFilter !== null
            ? t('mcp.servers.filterEmpty')
            : t('mcp.servers.empty')
        }
        columns={servers.columns}
        pagination={false}
        scroll={{ x: 1280 }}
        tableLabelKey="mcp.servers.tableLabel"
      />
      <PageBar
        page={read.page}
        marginTop={0}
        onChange={(current, size) => {
          read.setPageSize(size);
          read.setPageNo(current);
        }}
      />

      <McpServerEditorDrawer
        open={editorOpen}
        editor={servers.editor}
        saving={servers.saving}
        writeFailure={writeFailure}
        onClose={servers.closeEditor}
        onClearWriteFailure={servers.clearWriteFailure}
        onSave={(values) => void servers.save(values)}
      />

      {servers.toolsServer === null ? null : (
        <McpServerToolsDrawer
          server={servers.toolsServer}
          onClose={() => servers.setToolsServer(null)}
          onChanged={async () => {
            await read.reload();
          }}
        />
      )}
    </Flex>
  );
}
