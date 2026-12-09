import {
  ArrowLeftOutlined,
  FolderAddOutlined,
  ReloadOutlined,
  UploadOutlined,
} from '@ant-design/icons';
import { Alert, Breadcrumb, Button, Card, Checkbox, Space, Typography, Upload } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  deleteAssetEntry,
  downloadAssetFile,
  isFailure,
  listAssetFiles,
  uploadAssetFile,
  type AssetExtractReport,
  type AssetFileEntry,
  type AssetListing,
  type AssetView,
  type AssetWritten,
  type Failure,
} from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { InlineFailures } from '../components/InlineFailures';
import { escalatedFailure } from '../components/failurePolicy';
import { t } from '../i18n/i18n';
import { usePermissions } from '../permissions/PermissionProvider';
import {
  ChmodModal,
  CompressModal,
  ExtractModal,
  NewDirModal,
  RenameModal,
} from './assetfiles/EntryModals';
import { FileTable } from './assetfiles/FileTable';
import { TextDrawer } from './assetfiles/TextDrawer';
import { crumbs, join } from './assetfiles/paths';

/**
 * One SSH asset's filesystem. The read half arrived in T198; T199 adds the write half: an editor whose save
 * carries the digest it read (so a body somebody else changed is refused, not overwritten), upload with an
 * explicit overwrite choice, a directory creator, and rename/delete on each row.
 *
 * <p>The screen is an internal view of the asset screen rather than a ninth menu: the operator arrives from
 * the row they already chose. A directory is entered, a text file opens in a drawer, and a link is never
 * followed by any button - the control plane refuses that, so a button offering it would always fail.
 *
 * <p>M2 (2026-11-12): the table, the editor drawer and the three entry dialogs live in {@code assetfiles/};
 * this file owns the listing, the actions it keeps (download, upload, delete) and the notices they earn.
 */
export function AssetFilesScreen(props: {
  asset: AssetView;
  report: Reporter;
  /**
   * The roster's way back. Omitted on the asset page's 文件 tab, where the tab bar is the way back and a
   * second back button would only compete with it.
   */
  onBack?: () => void;
}) {
  const { asset, report, onBack } = props;
  const permissions = usePermissions();
  // Reading the directory is READ_FILES; every write inside it is MANAGE_FILES (the same gate the server's
  // WriteAssetFileUseCase applies). A custom role may hold the read without the write, and it must not be
  // shown buttons that are guaranteed to answer 403.
  const canWrite = permissions.can('MANAGE_FILES');
  const onRead = report('asset-files');
  // Upload, download and delete are actions on the directory, not its answer: their refusals stay global.
  const onWrite = report('asset-files-write');
  const [listing, setListing] = useState<AssetListing | null>(null);
  const [readFailures, setReadFailures] = useState<{ listing?: Failure }>({});
  const [loading, setLoading] = useState(true);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [replaceExisting, setReplaceExisting] = useState(false);
  const [textPath, setTextPath] = useState<string | null>(null);
  const [newDirOpen, setNewDirOpen] = useState(false);
  const [renaming, setRenaming] = useState<AssetFileEntry | null>(null);
  const [chmodTarget, setChmodTarget] = useState<AssetFileEntry | null>(null);
  const [selected, setSelected] = useState<string[]>([]);
  const [extractTarget, setExtractTarget] = useState<AssetFileEntry | null>(null);
  const [compressOpen, setCompressOpen] = useState(false);
  // The table's paging is controlled here because a listing is one directory read whole: antd would keep
  // its own page number across a directory swap and resurrect it in a later, larger directory.
  const [paging, setPaging] = useState({ current: 1, pageSize: 10 });

  const directory = listing?.path ?? '/';

  // Clicking through directories fires reads that can land out of order; only the last one may write.
  const seqRef = useRef(0);

  const load = useCallback(
    async (path: string) => {
      const seq = ++seqRef.current;
      setLoading(true);
      setSelected([]);
      const answer = await listAssetFiles(asset.id, path);
      if (seq !== seqRef.current) {
        return;
      }
      if (isFailure(answer)) {
        setReadFailures({ listing: answer });
        // A refresh of the directory already on screen keeps its rows; a directory that was never read has
        // nothing to keep, and the panel says so instead of showing another directory's files.
        setListing((current) => (current !== null && current.path === path ? current : null));
        onRead(escalatedFailure([answer]));
      } else {
        setReadFailures({});
        onRead(null);
        setListing(answer);
        // A delete or a refresh can shrink the directory under the page the operator stands on; clamp so
        // the stored page never points past the end and comes back if the directory grows again.
        setPaging((current) => ({
          pageSize: current.pageSize,
          current: Math.min(
            current.current,
            Math.max(1, Math.ceil(answer.entries.length / current.pageSize)),
          ),
        }));
      }
      setLoading(false);
    },
    [asset.id, onRead],
  );

  const navigate = useCallback(
    (path: string) => {
      setPaging((current) => ({ ...current, current: 1 }));
      void load(path);
    },
    [load],
  );

  useEffect(() => {
    void load('/');
  }, [load]);

  const download = useCallback(
    async (entry: AssetFileEntry) => {
      const path = join(directory, entry.name);
      setBusy(`download:${path}`);
      const answer = await downloadAssetFile(asset.id, path);
      setBusy(null);
      if (isFailure(answer)) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      const url = URL.createObjectURL(answer.blob);
      const anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = answer.filename;
      anchor.click();
      // Revoke on the next tick: revoking synchronously can cancel the download before the browser has
      // taken the object URL, which loses the file on some engines.
      window.setTimeout(() => URL.revokeObjectURL(url), 0);
    },
    [asset.id, directory, onWrite],
  );

  const upload = useCallback(
    async (file: File) => {
      const path = join(directory, file.name);
      setBusy('upload');
      const answer = await uploadAssetFile(asset.id, path, file, replaceExisting);
      setBusy(null);
      if (isFailure(answer)) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      setNotice(t('assets.files.uploadDone', { path: answer.path, size: answer.size }));
      void load(directory);
    },
    [asset.id, directory, load, onWrite, replaceExisting],
  );

  const remove = useCallback(
    async (entry: AssetFileEntry) => {
      setBusy(`delete:${entry.name}`);
      const answer = await deleteAssetEntry(
        asset.id,
        join(directory, entry.name),
        entry.type === 'DIR',
      );
      setBusy(null);
      if (answer !== true) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      setNotice(t('assets.files.deleted', { name: entry.name }));
      void load(directory);
    },
    [asset.id, directory, load, onWrite],
  );

  const openText = useCallback(
    (entry: AssetFileEntry) => {
      const path = join(directory, entry.name);
      setBusy(`text:${path}`);
      setTextPath(path);
    },
    [directory],
  );

  const onLoaded = useCallback(() => setBusy(null), []);
  const onSaved = useCallback(
    (path: string) => {
      setNotice(t('assets.files.saved', { path }));
      void load(directory);
    },
    [directory, load],
  );
  const onCreated = useCallback(
    (name: string) => {
      setNotice(t('assets.files.dirCreated', { name }));
      setNewDirOpen(false);
      void load(directory);
    },
    [directory, load],
  );
  const onRenamed = useCallback(
    (from: string, to: string) => {
      setNotice(t('assets.files.renamed', { from, to }));
      setRenaming(null);
      void load(directory);
    },
    [directory, load],
  );
  const onChmodDone = useCallback(
    (name: string, mode: string) => {
      setNotice(t('assets.files.chmodDone', { name, mode }));
      setChmodTarget(null);
      void load(directory);
    },
    [directory, load],
  );
  const onExtracted = useCallback(
    (report: AssetExtractReport) => {
      setNotice(t('assets.files.extractDone', { files: report.files, bytes: report.bytes }));
      setExtractTarget(null);
      void load(directory);
    },
    [directory, load],
  );
  const onCompressed = useCallback(
    (written: AssetWritten) => {
      setNotice(t('assets.files.compressDone', { path: written.path, size: written.size }));
      setCompressOpen(false);
      setSelected([]);
      void load(directory);
    },
    [directory, load],
  );
  const selectedEntries = (listing?.entries ?? []).filter((entry) => selected.includes(entry.name));

  return (
    <Card
      title={
        <Space size={8}>
          {onBack === undefined ? null : (
            <Button type="text" size="small" icon={<ArrowLeftOutlined />} onClick={onBack}>
              {t('assets.files.back')}
            </Button>
          )}
          <span>{asset.name}</span>
          <Typography.Text type="secondary">
            {asset.username}@{asset.host}:{asset.port}
          </Typography.Text>
        </Space>
      }
      extra={
        <Space>
          {canWrite ? (
            <Button size="small" icon={<FolderAddOutlined />} onClick={() => setNewDirOpen(true)}>
              {t('assets.files.newDir')}
            </Button>
          ) : null}
          {canWrite ? (
            <Button
              size="small"
              disabled={selected.length === 0}
              onClick={() => setCompressOpen(true)}
            >
              {t('assets.files.compress')}
            </Button>
          ) : null}
          {canWrite ? (
            <Upload
              beforeUpload={(file) => {
                void upload(file);
                return false;
              }}
              showUploadList={false}
            >
              <Button size="small" icon={<UploadOutlined />} loading={busy === 'upload'}>
                {t('assets.files.upload')}
              </Button>
            </Upload>
          ) : null}
          {canWrite ? (
            <Checkbox
              checked={replaceExisting}
              onChange={(event) => setReplaceExisting(event.target.checked)}
            >
              {t('assets.files.uploadReplace')}
            </Checkbox>
          ) : null}
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void load(directory)}
          >
            {t('common.refresh')}
          </Button>
        </Space>
      }
    >
      <Typography.Paragraph type="secondary">{t('assets.files.explainer')}</Typography.Paragraph>
      {notice !== null ? (
        <Alert
          type="success"
          showIcon
          closable
          title={notice}
          style={{ marginBottom: 'var(--lp-space-3)' }}
          onClose={() => setNotice(null)}
        />
      ) : null}
      <Breadcrumb
        style={{ marginBottom: 'var(--lp-space-3)' }}
        items={crumbs(directory).map((crumb) => ({
          title: (
            <Button
              type="link"
              size="small"
              style={{ padding: 'var(--lp-space-0)' }}
              onClick={() => navigate(crumb.path)}
            >
              {crumb.label}
            </Button>
          ),
        }))}
      />
      <InlineFailures failures={[readFailures.listing]} onRetry={() => void load(directory)} />
      <FileTable
        listing={listing}
        loading={loading}
        busy={busy}
        canWrite={canWrite}
        selected={selected}
        page={paging.current}
        pageSize={paging.pageSize}
        onSelected={setSelected}
        onPageChange={(current, pageSize) => setPaging({ current, pageSize })}
        onEnter={navigate}
        onOpenText={openText}
        onDownload={(entry) => void download(entry)}
        onExtract={setExtractTarget}
        onRename={setRenaming}
        onChmod={setChmodTarget}
        onRemove={(entry) => void remove(entry)}
      />

      <TextDrawer
        assetId={asset.id}
        path={textPath}
        canWrite={canWrite}
        report={report}
        onClose={() => setTextPath(null)}
        onSaved={onSaved}
        onLoaded={onLoaded}
      />
      <NewDirModal
        assetId={asset.id}
        directory={directory}
        open={newDirOpen}
        report={report}
        onClose={() => setNewDirOpen(false)}
        onCreated={onCreated}
      />
      <RenameModal
        assetId={asset.id}
        directory={directory}
        entry={renaming}
        report={report}
        onClose={() => setRenaming(null)}
        onRenamed={onRenamed}
      />
      <ChmodModal
        assetId={asset.id}
        directory={directory}
        entry={chmodTarget}
        report={report}
        onClose={() => setChmodTarget(null)}
        onDone={onChmodDone}
      />
      <ExtractModal
        assetId={asset.id}
        directory={directory}
        entry={extractTarget}
        report={report}
        onClose={() => setExtractTarget(null)}
        onDone={onExtracted}
      />
      <CompressModal
        assetId={asset.id}
        directory={directory}
        open={compressOpen}
        entries={selectedEntries}
        report={report}
        onClose={() => setCompressOpen(false)}
        onDone={onCompressed}
      />
    </Card>
  );
}
