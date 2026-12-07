import { ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Empty, Modal, Select, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  browseAgentFiles,
  isFailure,
  listAgentFileRoots,
  pullFile,
  readAgentFileText,
  type Agent,
  type AgentFileText,
  type Failure,
  type FileEntry,
} from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { TruncationNotice } from '../../components/TruncationNotice';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';

function when(millis: number): string {
  return millis > 0 ? new Date(millis).toLocaleString() : '—';
}

function humanSize(bytes: number): string {
  if (bytes < 1024) {
    return `${bytes} B`;
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KiB`;
  }
  return `${(bytes / (1024 * 1024)).toFixed(1)} MiB`;
}

/** The machine panel's read-only file browser (M15-6): roots, one directory, a bounded text preview. */
export function FileBrowserCard(props: {
  agent: Agent;
  report: import('../../components/FailureAlert').Reporter;
}) {
  // The reporter is a fresh closure each render; keeping it in a ref stops the load effect from looping.
  const readReporter = useRef(props.report('agent-files'));
  readReporter.current = props.report('agent-files');
  // A download is a one-off fetch with a browser side effect, not panel data: its refusal stays a shell
  // alert rather than an inline stack that could not meaningfully retry it.
  const downloadReporter = useRef(props.report('agent-files-download'));
  downloadReporter.current = props.report('agent-files-download');
  const [readFailures, setReadFailures] = useState<{ listing?: Failure; preview?: Failure }>({});
  const readFailuresRef = useRef<{ listing?: Failure; preview?: Failure }>({});
  const noteReadFailure = useCallback((key: 'listing' | 'preview', failure: Failure | null) => {
    const next = { ...readFailuresRef.current };
    if (failure === null) {
      delete next[key];
    } else {
      next[key] = failure;
    }
    readFailuresRef.current = next;
    setReadFailures(next);
    readReporter.current(escalatedFailure(Object.values(next)));
  }, []);
  const [roots, setRoots] = useState<FileEntry[]>([]);
  const [rootId, setRootId] = useState<string | null>(null);
  const [path, setPath] = useState('');
  const [entries, setEntries] = useState<FileEntry[]>([]);
  // The directory was longer than the protocol's window, so what is on screen is not all of it.
  const [truncated, setTruncated] = useState(false);
  const [loading, setLoading] = useState(false);
  const [preview, setPreview] = useState<{ file: FileEntry; view: AgentFileText } | null>(null);
  // A click on a file waits for a read and a click on download waits for a pull; both used to look like
  // nothing happened, and the download button could be pressed again while the first one was in flight.
  const [openingPath, setOpeningPath] = useState<string | null>(null);
  const [downloadingPath, setDownloadingPath] = useState<string | null>(null);
  // The file whose text read failed, so the inline retry re-asks that same file.
  const previewTarget = useRef<FileEntry | null>(null);
  // Controlled paging: the browser reads a whole directory, so a page number must belong to the directory
  // it was chosen in. antd's own state would keep it and clamp it into the next directory instead.
  const [paging, setPaging] = useState({ current: 1, pageSize: 10 });
  // The root and path actually on screen; compared before a read so only a real move resets the page.
  const shownRef = useRef<{ root: string | null; path: string }>({ root: null, path: '' });

  const loadRoots = useCallback(async () => {
    const answer = await listAgentFileRoots(props.agent.id);
    if (isFailure(answer)) {
      noteReadFailure('listing', answer);
      return;
    }
    noteReadFailure('listing', null);
    setRoots(answer);
    setRootId((current) => current ?? answer[0]?.name ?? null);
  }, [noteReadFailure, props.agent.id]);

  const loadPath = useCallback(
    async (root: string, nextPath: string) => {
      const shown = shownRef.current;
      // A refresh re-reads the directory on screen and keeps the page; a move starts at the first page.
      const moved = shown.root !== root || shown.path !== nextPath;
      setLoading(true);
      const answer = await browseAgentFiles(props.agent.id, root, nextPath);
      setLoading(false);
      if (isFailure(answer)) {
        noteReadFailure('listing', answer);
        return;
      }
      noteReadFailure('listing', null);
      shownRef.current = { root, path: nextPath };
      setPath(nextPath);
      setEntries(answer.entries);
      setTruncated(answer.truncated);
      setPaging((current) => ({
        pageSize: current.pageSize,
        current: moved
          ? 1
          : Math.min(
              current.current,
              Math.max(1, Math.ceil(answer.entries.length / current.pageSize)),
            ),
      }));
    },
    [noteReadFailure, props.agent.id],
  );

  useEffect(() => {
    void loadRoots();
  }, [loadRoots]);

  useEffect(() => {
    if (rootId !== null) {
      void loadPath(rootId, '');
    }
  }, [loadPath, rootId]);

  const openText = useCallback(
    async (entry: FileEntry) => {
      if (rootId === null) {
        return;
      }
      previewTarget.current = entry;
      setOpeningPath(entry.path);
      const answer = await readAgentFileText(props.agent.id, rootId, entry.path);
      setOpeningPath(null);
      if (isFailure(answer)) {
        noteReadFailure('preview', answer);
        return;
      }
      noteReadFailure('preview', null);
      setPreview({ file: entry, view: answer });
    },
    [noteReadFailure, props.agent.id, rootId],
  );

  const open = useCallback(
    async (entry: FileEntry) => {
      if (rootId === null) {
        return;
      }
      if (entry.directory) {
        void loadPath(rootId, entry.path);
        return;
      }
      await openText(entry);
    },
    [rootId, loadPath, openText],
  );

  const download = useCallback(
    async (entry: FileEntry) => {
      if (rootId === null) {
        return;
      }
      setDownloadingPath(entry.path);
      const answer = await pullFile(props.agent.id, rootId, entry.path);
      setDownloadingPath(null);
      if (isFailure(answer)) {
        downloadReporter.current(answer);
        return;
      }
      downloadReporter.current(null);
      const url = URL.createObjectURL(answer.blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = answer.filename;
      link.click();
      // Revoke on the next tick: revoking synchronously can cancel the download before the browser has
      // taken the object URL, which loses the file on some engines.
      window.setTimeout(() => URL.revokeObjectURL(url), 0);
    },
    [rootId, props.agent.id],
  );

  const columns: TableProps<FileEntry>['columns'] = useMemo(
    () => [
      {
        title: t('files.name'),
        key: 'name',
        render: (_, entry) => (
          <Button
            type="link"
            size="small"
            loading={openingPath === entry.path}
            onClick={() => void open(entry)}
          >
            {entry.directory ? `${entry.name}/` : entry.name}
          </Button>
        ),
      },
      {
        title: t('files.size'),
        key: 'size',
        width: 120,
        render: (_, entry) => (entry.directory ? '—' : humanSize(entry.sizeBytes)),
      },
      {
        title: t('files.modified'),
        key: 'modified',
        width: 190,
        render: (_, entry) => when(entry.modifiedAtEpochMillis),
      },
      {
        title: t('common.actions'),
        key: 'download',
        width: 90,
        render: (_, entry) =>
          entry.directory ? null : (
            <Button
              size="small"
              loading={downloadingPath === entry.path}
              disabled={downloadingPath !== null && downloadingPath !== entry.path}
              onClick={() => void download(entry)}
            >
              {t('files.download')}
            </Button>
          ),
      },
    ],
    [t, openingPath, open, humanSize, when, downloadingPath, download],
  );

  const segments = path === '' ? [] : path.split('/');

  return (
    <Card
      title={t('files.title')}
      extra={
        <Space size={8} wrap>
          <Select
            size="small"
            aria-label={t('files.root')}
            style={{ minWidth: 140 }}
            value={rootId ?? undefined}
            placeholder={t('files.root')}
            options={roots.map((root) => ({ value: root.name, label: root.name }))}
            onChange={(value) => setRootId(value)}
          />
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => rootId !== null && void loadPath(rootId, path)}
          >
            {t('common.refresh')}
          </Button>
        </Space>
      }
    >
      <InlineFailures
        failures={[readFailures.listing, readFailures.preview]}
        onRetry={() => {
          void loadRoots();
          if (rootId !== null) {
            void loadPath(rootId, path);
          }
          const entry = previewTarget.current;
          if (entry !== null && readFailures.preview !== undefined) {
            void openText(entry);
          }
        }}
      />
      <Space size={4} wrap style={{ marginBottom: 'var(--lp-space-2)' }}>
        <Button
          size="small"
          type="link"
          onClick={() => rootId !== null && void loadPath(rootId, '')}
        >
          {rootId ?? t('files.root')}
        </Button>
        {segments.map((segment, index) => (
          <Button
            key={segments.slice(0, index + 1).join('/')}
            size="small"
            type="link"
            onClick={() =>
              rootId !== null && void loadPath(rootId, segments.slice(0, index + 1).join('/'))
            }
          >
            {segment}
          </Button>
        ))}
      </Space>
      <TruncationNotice truncated={truncated} message={t('files.listTruncated')} />
      <ReadableTable
        tableId="agent-files"
        rowKey="path"
        size="small"
        // A directory reads back whole, up to the protocol's listing window; paging locally keeps that
        // worst case from becoming a thousand DOM rows under one another.
        pagination={{
          current: paging.current,
          pageSize: paging.pageSize,
          onChange: (current, pageSize) => setPaging({ current, pageSize }),
          showSizeChanger: true,
          pageSizeOptions: [10, 20, 50, 100],
          hideOnSinglePage: true,
        }}
        loading={loading}
        columns={columns}
        reading={entries}
        emptyText={<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('files.empty')} />}
        scroll={{ x: 580 }}
      />
      <Modal
        open={preview !== null}
        title={preview?.file.path ?? ''}
        width={860}
        onCancel={() => setPreview(null)}
        footer={
          preview === null ? null : (
            <Button onClick={() => void download(preview.file)}>{t('files.download')}</Button>
          )
        }
      >
        {preview?.view.truncated ? (
          <Alert
            type="warning"
            showIcon
            title={t('files.truncated')}
            style={{ marginBottom: 'var(--lp-space-2)' }}
          />
        ) : null}
        {preview?.view.binary ? (
          <Alert type="info" showIcon title={t('files.binary')} />
        ) : (
          <pre style={{ maxHeight: 520, overflow: 'auto', whiteSpace: 'pre-wrap' }}>
            {preview?.view.text ?? ''}
          </pre>
        )}
        <Typography.Text type="secondary">
          {humanSize(preview?.view.sizeBytes ?? 0)}
        </Typography.Text>
      </Modal>
    </Card>
  );
}
