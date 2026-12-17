import { App as AntApp, Button, Card, Pagination, Space, Tag, Typography } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  copyPipeline,
  deletePipeline,
  isFailure,
  listPipelines,
  setPipelineEnabled,
  startPipeline,
  type Page,
  type PipelineDefinitionSummaryView,
  type PipelineDefinitionView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { useReadFailure } from '../../hooks/useReadFailure';
import { usePermissions } from '../../permissions/PermissionProvider';
import { PipelineEditor } from './PipelineEditor';
import { PipelineCopyDialog } from './PipelineCopyDialog';
import { PipelineListToolbar } from './PipelineListToolbar';
import { clearReturnContext, readReturnContext } from './navigation';
import { usePipelineListColumns } from './pipelineListColumns';

export function PipelineList(props: {
  current: number;
  size: number;
  name: string;
  listPrefix: string;
  listContext: string;
  onPageChange: (current: number, size: number) => void;
  onNameChange: (name: string) => void;
  onOpen: (id: string) => void;
  onOpenRun: (definitionId: string, runId: string) => void;
  onOpenTemplates: () => void;
  onOpenGrants: () => void;
  onOpenAdmission: () => void;
}) {
  const permissions = usePermissions();
  const mayReadPipelines = permissions.can('READ_PIPELINES');
  const onReadFailure = useReport('pipeline-list');
  const onWriteFailure = useReport('pipeline-write');
  const [readFailure, setReadFailure] = useReadFailure();
  const [page, setPage] = useState<Page<PipelineDefinitionSummaryView> | null>(null);
  const { current, size, name } = props;
  // Opening a row unmounts this list; the fragment keeps page/filter, and this bookmark restores the
  // scroll position and puts focus back on the same row's Detail control. Consume it only once the row
  // exists: the first paint can still be a skeleton or a previous page while the answer is in flight.
  useEffect(() => {
    if (page === null) return;
    const target = readReturnContext();
    const prefix = props.listPrefix || props.listContext;
    // Browser Back/Forward restores focus itself. A forward navigation has usually already restored the
    // button and consumed the bookmark; do not steal focus again from the history-restored element.
    if (target === null || target.prefix !== prefix) return;
    let frame = 0;
    let cancelled = false;
    const restore = () => {
      if (cancelled) return;
      const button = document.querySelector<HTMLElement>(`[data-pipeline-return="${target.id}"]`);
      if (button) {
        const scroller =
          document.querySelector<HTMLElement>('.lp-page') ??
          document.querySelector<HTMLElement>('.lp-content');
        if (scroller) scroller.scrollTop = target.scrollTop;
        if (!button.matches(':focus')) button.focus({ preventScroll: true });
        clearReturnContext();
        return;
      }
      frame = requestAnimationFrame(restore);
    };
    frame = requestAnimationFrame(restore);
    return () => {
      cancelled = true;
      cancelAnimationFrame(frame);
    };
  }, [page, props.listPrefix, props.listContext]);
  const [loading, setLoading] = useState(true);
  const [editor, setEditor] = useState<PipelineDefinitionView | 'new' | null>(null);
  const [copying, setCopying] = useState<PipelineDefinitionSummaryView | null>(null);
  const [copyName, setCopyName] = useState('');
  const [busy, setBusy] = useState<string | null>(null);
  // The draft keeps typing off the URL and out of the fetch loop until the operator commits with Enter or
  // the search button; every keystroke used to refetch, so a long name meant a dozen requests.
  const [nameDraft, setNameDraft] = useState(name);
  useEffect(() => {
    setNameDraft(name);
  }, [name]);
  // Write actions close silently otherwise; a short confirmation is the difference between "did it work"
  // and a refreshed table nobody trusts.
  const { message } = AntApp.useApp();

  const reload = useCallback(async () => {
    setLoading(true);
    if (!mayReadPipelines) {
      setPage({ records: [], total: 0, current, size, pages: 0 });
      setReadFailure(null);
      onReadFailure(null);
      setLoading(false);
      return true;
    }
    const answer = await listPipelines(current, size, name || undefined);
    if (isFailure(answer)) {
      setReadFailure(answer);
      setPage(null);
    } else {
      setPage(answer);
      setReadFailure(null);
    }
    onReadFailure(escalatedFailure([isFailure(answer) ? answer : null]));
    setLoading(false);
    return !isFailure(answer);
  }, [current, size, name, mayReadPipelines, onReadFailure, setReadFailure]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, {
    subject: mayReadPipelines ? 'tenant-pipelines' : 'platform-admission',
  });
  // The live-refresh contract re-reads on mount and on a subject change; the page's own parameters are not
  // part of that. A filter or page change lands in the fragment first, so without this effect the table would
  // keep showing the previous slice until the next poll or focus event.
  useEffect(() => {
    void refresh();
  }, [refresh, current, size, name]);

  const run = useCallback(
    async (id: string) => {
      setBusy(id);
      const answer = await startPipeline(id);
      setBusy(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      props.onOpenRun(id, answer.id);
    },
    [onWriteFailure, props.onOpenRun],
  );

  const dryRun = useCallback(
    async (id: string) => {
      setBusy(id);
      const answer = await startPipeline(id, undefined, undefined, 5, true);
      setBusy(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      props.onOpenRun(id, answer.id);
    },
    [onWriteFailure, props.onOpenRun],
  );

  // biome-ignore lint/correctness/useExhaustiveDependencies: antd's message.success is a stable static API, not render state
  const remove = useCallback(
    async (row: PipelineDefinitionSummaryView) => {
      setBusy(row.id);
      const answer = await deletePipeline(row.id);
      setBusy(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      message.success(t('pipelines.deleteDone', { name: row.name }));
      void refresh();
    },
    [onWriteFailure, refresh, t],
  );

  const toggle = useCallback(
    async (row: PipelineDefinitionSummaryView) => {
      setBusy(row.id);
      const answer = await setPipelineEnabled(row.id, !row.enabled);
      setBusy(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      void refresh();
    },
    [onWriteFailure, refresh],
  );

  const copy = async () => {
    if (!copying) return;
    setBusy(copying.id);
    const answer = await copyPipeline(copying.id, copyName);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    message.success(t('pipelines.copySaved', { name: copyName }));
    setCopying(null);
    setCopyName('');
    void refresh();
  };

  const columns = usePipelineListColumns({
    permissions,
    busy,
    toggle,
    run,
    dryRun,
    remove,
    onOpen: props.onOpen,
    listPrefix: props.listPrefix,
    listContext: props.listContext,
    setEditor,
    setCopying,
    setCopyName,
  });

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
        <PipelineListToolbar
          permissions={permissions}
          loading={loading}
          nameDraft={nameDraft}
          onNameDraftChange={setNameDraft}
          onNameChange={props.onNameChange}
          onCreate={() => setEditor('new')}
          onOpenTemplates={props.onOpenTemplates}
          onOpenGrants={props.onOpenGrants}
          onOpenAdmission={props.onOpenAdmission}
          onRefresh={() => void refresh()}
        />
        <ReadableTable
          tableId="pipelines-definitions"
          rowKey="id"
          size="small"
          loading={loading}
          reading={page?.records ?? null}
          columns={columns}
          pagination={false}
          tableLabelKey="pipelines.title"
          unreadText={t('pipelines.list.unread')}
          emptyText={
            name.trim().length > 0 ? (
              <Space orientation="vertical" size={8}>
                <Typography.Text>{t('pipelines.list.filterEmpty', { name })}</Typography.Text>
                <Button size="small" onClick={() => props.onNameChange('')}>
                  {t('common.clearFilter')}
                </Button>
              </Space>
            ) : (
              <Typography.Text>{t('pipelines.empty')}</Typography.Text>
            )
          }
        />
        <Space>
          <Pagination
            current={current}
            pageSize={size}
            total={page?.total ?? 0}
            showSizeChanger
            onChange={(next, nextSize) => props.onPageChange(next, nextSize)}
          />
          <span>{lastReadAt?.toLocaleString() ?? ''}</span>
          {stale ? (
            <Tag color="warning">
              {t('common.readStale', { at: lastReadAt?.toLocaleString() ?? '' })}
            </Tag>
          ) : null}
        </Space>
      </Space>
      {editor ? (
        <PipelineEditor
          initial={editor === 'new' ? null : editor}
          // The edited definition's own switch, not the first row of the list: a list page can hold
          // definitions whose graph-editor flags differ, and the row the operator opened is the one that
          // counts. A brand-new definition has no row of its own, so the list's answer stays the proxy.
          graphEditorEnabled={
            editor === 'new'
              ? (page?.records[0]?.graphEditorEnabled ?? true)
              : editor.graphEditorEnabled
          }
          onCancel={() => setEditor(null)}
          onSaved={() => {
            setEditor(null);
            void refresh();
          }}
        />
      ) : null}
      <PipelineCopyDialog
        open={copying != null}
        name={copyName}
        busy={busy != null}
        onNameChange={setCopyName}
        onOk={() => void copy()}
        onCancel={() => setCopying(null)}
      />
    </Card>
  );
}
