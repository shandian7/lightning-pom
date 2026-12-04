import { ArrowLeftOutlined } from '@ant-design/icons';
import {
  Button,
  Card,
  Descriptions,
  Flex,
  Form,
  Popconfirm,
  Space,
  Spin,
  Tabs,
  Tag,
  Typography,
} from 'antd';
import { useEffect, useRef, useState } from 'react';
import {
  deleteScript,
  isScriptFailure,
  readScript,
  updateScript,
  type Failure,
  type ScriptView,
} from '../../api/api';
import { when } from '../../utils/time';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t, type MessageKey } from '../../i18n/i18n';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { Can } from '../../permissions/PermissionProvider';
import { BODY_STYLE } from './constants';
import { RunPanel } from './RunPanel';
import { ScriptForm, type ScriptFormValues } from './ScriptForm';
import { ScriptHistory } from './ScriptHistory';
import { TriggersPanel } from './TriggersPanel';

export const SCRIPT_SECTIONS = ['content', 'run', 'history', 'triggers'] as const;
export type ScriptSection = (typeof SCRIPT_SECTIONS)[number];

export function scriptSectionOf(value: string | undefined): ScriptSection {
  return (SCRIPT_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as ScriptSection)
    : 'content';
}

/**
 * One script as its own page. The library used to carry the body, the run form, the history table and the
 * trigger drawer as row buttons and overlays; the tab bar is the split between what the script says and the
 * three things an operator does with it. The section is a hash segment (`#/scripts/<id>/history`), so a
 * hand-over link opens the same tab.
 */
export function ScriptDetail(props: {
  scriptId: string;
  initialScript: ScriptView | null;
  section: ScriptSection;
  autoOpenRunId?: string | null;
  onOpenRun?: (runId: string) => void;
  onCloseRun?: () => void;
  onSection: (next: ScriptSection) => void;
  onBack: () => void;
  onListChanged: () => void;
  report: Reporter;
}) {
  const onRead = props.report('script-detail');
  const [script, setScript] = useState<ScriptView | null>(() =>
    props.initialScript !== null && props.initialScript.id === props.scriptId
      ? props.initialScript
      : null,
  );
  const [loading, setLoading] = useState(script === null);
  const [readFailures, setReadFailures] = useState<{ script?: Failure }>({});
  const [readEpoch, setReadEpoch] = useState(0);
  const attempted = useRef<string | null>(null);

  // The list already holds the row when the operator clicked it. A direct link has no row, so it reads the
  // one script; either way an updated list can hand a newer copy of the same script.
  useEffect(() => {
    if (props.initialScript !== null && props.initialScript.id === props.scriptId) {
      setScript(props.initialScript);
      setLoading(false);
    }
  }, [props.scriptId, props.initialScript]);

  useEffect(() => {
    if (script !== null && script.id === props.scriptId) {
      setLoading(false);
      return;
    }
    // One read per id. A failed read is an answer too; without this guard the null it leaves behind is a
    // dependency change that would ask the same unreadable id again forever.
    if (attempted.current === props.scriptId) {
      return;
    }
    attempted.current = props.scriptId;
    let live = true;
    setLoading(true);
    void readScript(props.scriptId).then((answer) => {
      if (!live) {
        return;
      }
      setLoading(false);
      if (isScriptFailure(answer)) {
        setReadFailures({ script: answer });
        // The page keeps the refusal beside its own card; only a shell decision goes further.
        onRead(escalatedFailure([answer]));
        setScript(null);
        return;
      }
      setReadFailures({});
      onRead(null);
      setScript(answer);
    });
    return () => {
      live = false;
    };
  }, [script, onRead, props.scriptId, readEpoch]);

  // The retry is the same read asked again, so the one-per-id guard is what it has to lift first.
  const retryRead = () => {
    attempted.current = null;
    setReadEpoch((value) => value + 1);
  };

  return (
    <>
      <div className="lp-detail-head">
        <Button
          type="text"
          className="lp-detail-back"
          icon={<ArrowLeftOutlined />}
          onClick={props.onBack}
        >
          {t('scripts.detail.back')}
        </Button>
        {script !== null ? (
          <Flex vertical gap={4}>
            <Typography.Title level={2} className="lp-detail-title">
              {script.name}
            </Typography.Title>
            <Space size={10} wrap className="lp-detail-meta">
              <Tag>{t(`scripts.kind.${script.kind}` as MessageKey)}</Tag>
              <Typography.Text type="secondary">
                {t('scripts.updatedAt')}: {when(script.updatedAtEpochMillis)}
              </Typography.Text>
              <Typography.Text type="secondary">
                {t('scripts.updatedBy')}: {script.updatedBy}
              </Typography.Text>
            </Space>
          </Flex>
        ) : null}
      </div>

      <InlineFailures failures={[readFailures.script]} onRetry={retryRead} />

      {loading ? (
        <Card>
          <Spin description={t('scripts.loading')} />
        </Card>
      ) : script === null ? (
        <Card>
          <Typography.Text type="secondary">{t('scripts.detail.unread')}</Typography.Text>
        </Card>
      ) : (
        <Tabs
          className="lp-page-tabs"
          activeKey={props.section}
          onChange={(key) => props.onSection(scriptSectionOf(key))}
          destroyOnHidden
          items={[
            {
              key: 'content',
              label: t('scripts.section.content'),
              children: (
                <ScriptContent
                  script={script}
                  report={props.report}
                  onUpdated={setScript}
                  onDeleted={() => {
                    props.onListChanged();
                    props.onBack();
                  }}
                />
              ),
            },
            {
              key: 'run',
              label: t('scripts.section.run'),
              children: (
                <RunPanel script={script} report={props.report} onRan={props.onListChanged} />
              ),
            },
            {
              key: 'history',
              label: t('scripts.section.history'),
              children: (
                <ScriptHistory
                  script={script}
                  report={props.report}
                  autoOpenRunId={props.autoOpenRunId}
                  onOpenRun={props.onOpenRun}
                  onCloseRun={props.onCloseRun}
                />
              ),
            },
            {
              key: 'triggers',
              label: t('scripts.section.triggers'),
              children: <TriggersPanel script={script} report={props.report} />,
            },
          ]}
        />
      )}
    </>
  );
}

/**
 * The 内容 tab: the text an operator reviewed, plus the one write that changes it. The body renders exactly
 * as stored - placeholders stay visible, because expansion happens on the control plane and only for a run.
 */
function ScriptContent(props: {
  script: ScriptView;
  report: Reporter;
  onUpdated: (next: ScriptView) => void;
  onDeleted: () => void;
}) {
  const { script } = props;
  const writeFailure = useLocalWriteFailure(props.report, 'script-write');
  const [editing, setEditing] = useState(false);
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm<ScriptFormValues>();
  const draft = Form.useWatch([], form) as Partial<ScriptFormValues> | undefined;
  const currentValues: ScriptFormValues = {
    name: script.name,
    description: script.description,
    body: script.body,
    kind: script.kind,
    defaultArgs: script.defaultArgs,
  };
  const dirty =
    editing &&
    draft !== undefined &&
    (['name', 'description', 'body', 'kind', 'defaultArgs'] as const).some(
      (key) => (draft[key] ?? '') !== (currentValues[key] ?? ''),
    );
  const cancelEdit = () => {
    writeFailure.clear();
    setEditing(false);
  };
  const requestClose = useDirtyClose(dirty, cancelEdit);

  const startEdit = () => {
    writeFailure.clear();
    form.resetFields();
    form.setFieldsValue(currentValues);
    setEditing(true);
  };

  const onSave = async (values: ScriptFormValues) => {
    setBusy(true);
    const answer = await updateScript(script.id, {
      name: values.name,
      description: values.description ?? '',
      body: values.body,
      kind: values.kind,
      defaultArgs: values.defaultArgs ?? '',
      expectedUpdatedAtEpochMillis: script.updatedAtEpochMillis,
    });
    setBusy(false);
    if (isScriptFailure(answer)) {
      writeFailure.note(answer);
      return;
    }
    writeFailure.note(null);
    setEditing(false);
    props.onUpdated(answer);
  };

  const onDelete = async () => {
    setBusy(true);
    const answer = await deleteScript(script.id);
    setBusy(false);
    if (isScriptFailure(answer)) {
      writeFailure.note(answer);
      return;
    }
    writeFailure.note(null);
    props.onDeleted();
  };

  if (editing) {
    return (
      <Card title={t('scripts.edit')}>
        <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
        <ScriptForm
          form={form}
          busy={busy}
          submitLabel={t('scripts.save')}
          onFinish={(values) => void onSave(values)}
          onCancel={requestClose}
        />
      </Card>
    );
  }

  return (
    <Card
      title={t('scripts.content.title')}
      extra={
        <Space size={8}>
          <Can button="scripts.create">
            <Button size="small" onClick={startEdit}>
              {t('scripts.edit')}
            </Button>
          </Can>
          <Can button="scripts.create">
            <Popconfirm
              title={t('scripts.deleteConfirmTitle')}
              description={t('scripts.deleteConfirmBody')}
              okText={t('scripts.deleteOk')}
              cancelText={t('common.rethink')}
              onConfirm={() => void onDelete()}
            >
              <Button size="small" danger loading={busy}>
                {t('scripts.deleteOk')}
              </Button>
            </Popconfirm>
          </Can>
        </Space>
      }
    >
      <Flex vertical gap={12}>
        <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
        <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
          {script.description.length > 0 ? script.description : '—'}
        </Typography.Paragraph>
        <Typography.Text type="secondary">
          {t(script.kind === 'ARGV' ? 'scripts.argv' : 'scripts.body')}
        </Typography.Text>
        <pre style={BODY_STYLE}>{script.body}</pre>
        <Descriptions column={1} size="small">
          <Descriptions.Item label={t('scripts.defaultArgs')}>
            {script.defaultArgs.length > 0 ? script.defaultArgs : t('common.empty')}
          </Descriptions.Item>
          <Descriptions.Item label={t('scripts.createdAt')}>
            {when(script.createdAtEpochMillis)}
          </Descriptions.Item>
          <Descriptions.Item label={t('scripts.createdBy')}>{script.createdBy}</Descriptions.Item>
        </Descriptions>
      </Flex>
    </Card>
  );
}
