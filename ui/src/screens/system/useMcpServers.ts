// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  createMcpServer,
  deleteMcpServer,
  isFailure,
  listMcpServers,
  syncMcpServerTools,
  testMcpServer,
  updateMcpServer,
  type Failure,
  type McpConnectionTestView,
  type McpServerView,
  type McpToolSyncResult,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { usePagedRead } from '../../hooks/usePagedRead';
import { useReadFailure } from '../../hooks/useReadFailure';
import { mcpServerColumns } from './mcpServerColumns';
import {
  bodyOf,
  syncSummary,
  withEnabled,
  type EditorValues,
  type TestNotice,
} from './mcpServerForm';

/** The MCP server card's paged read, filters, editor drawer state and row writes. */
export function useMcpServers() {
  const onReadFailure = useReport('mcp.servers-read');
  const onWriteFailure = useReport('mcp.servers-write');
  const [readFailure, setReadFailure] = useReadFailure();
  const [writeFailure, setWriteFailure] = useState<Failure | null>(null);
  const [searchInput, setSearchInput] = useState('');
  const [query, setQuery] = useState('');
  const [enabledFilter, setEnabledFilter] = useState<boolean | null>(null);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [editor, setEditor] = useState<McpServerView | null | undefined>(undefined);
  const [saving, setSaving] = useState(false);
  const [tested, setTested] = useState<Record<string, TestNotice>>({});
  const [synced, setSynced] = useState<Record<string, string>>({});
  const [toolsServer, setToolsServer] = useState<McpServerView | null>(null);

  const fetchPage = useCallback(
    (current: number, size: number) =>
      listMcpServers(current, size, { q: query, enabled: enabledFilter }),
    [enabledFilter, query],
  );

  const read = usePagedRead<McpServerView>({
    fetch: fetchPage,
    onFailure: (next) => {
      setReadFailure(next);
      onReadFailure(next);
    },
  });

  // A delete or a stricter filter can leave the requested page past the last page. The server answer tells
  // us the new page count; clamp once, and let the normal effect fetch the corrected page.
  useEffect(() => {
    if (read.page === null) return;
    const last = Math.max(1, read.page.pages);
    if (read.pageNo > last) {
      read.setPageNo(last);
    }
  }, [read.page, read.pageNo, read.setPageNo]);

  const clearWriteFailure = useCallback(() => {
    setWriteFailure(null);
    onWriteFailure(null);
  }, [onWriteFailure]);

  const runAction = useCallback(
    async (id: string, action: () => Promise<unknown | Failure>): Promise<unknown | null> => {
      setBusyId(id);
      const answer = await action();
      setBusyId(null);
      if (isFailure(answer)) {
        setWriteFailure(answer);
        onWriteFailure(answer);
        return null;
      }
      clearWriteFailure();
      return answer;
    },
    [clearWriteFailure, onWriteFailure],
  );

  const openCreate = useCallback(() => {
    setEditor(null);
  }, []);

  const openEdit = useCallback((server: McpServerView) => {
    setEditor(server);
  }, []);

  const closeEditor = useCallback(() => {
    setEditor(undefined);
  }, []);

  const save = useCallback(
    async (values: EditorValues) => {
      const body = bodyOf(values.mcpServer);
      if (isFailure(body)) {
        setWriteFailure(body);
        return;
      }
      setSaving(true);
      const answer =
        editor === null || editor === undefined
          ? await createMcpServer(body)
          : await updateMcpServer(editor.id, body);
      setSaving(false);
      if (isFailure(answer)) {
        setWriteFailure(answer);
        onWriteFailure(answer);
        return;
      }
      clearWriteFailure();
      setEditor(undefined);
      await read.reload();
    },
    [clearWriteFailure, editor, onWriteFailure, read.reload],
  );

  const remove = useCallback(
    async (server: McpServerView) => {
      const answer = await runAction(server.id, () => deleteMcpServer(server.id));
      if (answer === null) return;
      if (toolsServer?.id === server.id) setToolsServer(null);
      await read.reload();
    },
    [read.reload, runAction, toolsServer?.id],
  );

  const toggleEnabled = useCallback(
    async (server: McpServerView) => {
      const answer = await runAction(server.id, () =>
        updateMcpServer(server.id, withEnabled(server, !server.enabled)),
      );
      if (answer === null) return;
      await read.reload();
    },
    [read.reload, runAction],
  );

  const test = useCallback(
    async (server: McpServerView) => {
      const answer = await runAction(server.id, () => testMcpServer(server.id));
      if (answer === null) return;
      const result = answer as McpConnectionTestView;
      setTested((current) => ({
        ...current,
        [server.id]: {
          ok: result.ok,
          category: result.category,
          toolCount: result.toolCount,
        },
      }));
    },
    [runAction],
  );

  const sync = useCallback(
    async (server: McpServerView) => {
      const answer = await runAction(server.id, () => syncMcpServerTools(server.id));
      if (answer === null) return;
      setSynced((current) => ({
        ...current,
        [server.id]: syncSummary(answer as McpToolSyncResult),
      }));
      await read.reload();
    },
    [read.reload, runAction],
  );

  const columns = useMemo(
    () =>
      mcpServerColumns({
        busyId,
        tested,
        synced,
        onEdit: openEdit,
        onTest: (server) => void test(server),
        onOpenTools: setToolsServer,
        onSync: (server) => void sync(server),
        onToggleEnabled: (server) => void toggleEnabled(server),
        onRemove: (server) => void remove(server),
      }),
    [busyId, openEdit, remove, sync, test, tested, toggleEnabled, synced],
  );

  return {
    readFailure,
    writeFailure,
    clearWriteFailure,
    searchInput,
    query,
    enabledFilter,
    read,
    columns,
    editor,
    editorOpen: editor !== undefined,
    saving,
    toolsServer,
    setToolsServer,
    openCreate,
    closeEditor,
    save,
    onSearchInput: (value: string) => {
      setSearchInput(value);
      if (value === '') {
        setQuery('');
        read.setPageNo(1);
      }
    },
    onSearch: (value: string) => {
      setQuery(value.trim());
      read.setPageNo(1);
    },
    onEnabledFilter: (value: boolean | null) => {
      setEnabledFilter(value);
      read.setPageNo(1);
    },
  };
}

export type McpServersModel = ReturnType<typeof useMcpServers>;
