import { Form, Modal } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  isFailure,
  listAgents,
  listScripts,
  startBuildRelease,
  viewBuildRelease,
  type Agent,
  type BuildConfigView,
  type BuildReleaseTargetWrite,
  type BuildReleaseView,
  type BuildReleaseWrite,
  type Failure,
  type ScriptView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { ReleaseFormBody, type ReleaseTargetForm } from './ReleaseFormBody';
import { ReleaseProgress, releaseModalFooter } from './ReleaseProgress';

const RELEASE_POLL_MILLIS = 1_500;

const LAST_FORM_KEY = 'lightningpom.release.last';
const RECENT_TARGETS_KEY = 'lightningpom.release.recent';
const RECENT_LIMIT = 8;

type ReleaseForm = {
  targets: ReleaseTargetForm[];
  preScriptId?: string;
  postScriptId?: string;
};

type RecentTarget = {
  targetAgentId: string;
  agentName: string;
  rootId: string;
  path: string;
};

/**
 * A release from history: the targets and scripts that batch used, plus the sentence that says why the
 * form was opened this way. The caller resolves the sentence so the modal never guesses the intent.
 */
export type ReleasePrefill = {
  targets: BuildReleaseTargetWrite[];
  preScriptId?: string | null;
  postScriptId?: string | null;
  notice?: string;
};

/** What the release form needs from the run: its id, and the number the title shows when known. */
export type ReleaseRun = { id: string; buildNo?: number };

function readStored<T>(key: string): T | null {
  try {
    const raw = localStorage.getItem(key);
    return raw === null ? null : (JSON.parse(raw) as T);
  } catch {
    return null;
  }
}

function store(key: string, value: unknown): void {
  try {
    localStorage.setItem(key, JSON.stringify(value));
  } catch {
    // A browser that refuses storage must not refuse the release.
  }
}

/**
 * Ships one succeeded run's artifacts to one or more managed agents.
 *
 * <p>The targets are rows rather than one machine because M8 is multi-machine: every row is an agent, a root and
 * a directory, and the same run is fanned out to all of them. The list is remembered (and the targets recently
 * used are offered as a shortcut) so the common case - release the same build to the same machines - is two
 * clicks. The batch answers `SUCCEEDED`, `PARTIAL` or `FAILED`; the target table names the machines behind that
 * split.
 *
 * <p>The directory must already exist: the agent does not create one, which is what the pre script is for.
 */
export function ReleaseModal(props: {
  config: BuildConfigView;
  run: ReleaseRun;
  initial?: ReleasePrefill;
  report: Reporter;
  onClose: () => void;
  onDone: () => void;
}) {
  const onReadFailure = props.report('build-release-read');
  const onWriteFailure = props.report('build-release');

  const [readFailures, setReadFailures] = useState<{
    agents?: Failure;
    scripts?: Failure;
    release?: Failure;
  }>({});
  const [readEpoch, setReadEpoch] = useState(0);
  const [agents, setAgents] = useState<Agent[]>([]);
  const [scripts, setScripts] = useState<ScriptView[]>([]);
  const [recent, setRecent] = useState<RecentTarget[]>([]);
  const [releaseId, setReleaseId] = useState<string | null>(null);
  const releaseIdRef = useRef<string | null>(null);
  releaseIdRef.current = releaseId;
  const [release, setRelease] = useState<BuildReleaseView | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [duplicateError, setDuplicateError] = useState<string | null>(null);
  const [form] = Form.useForm<ReleaseForm>();

  const agentName = useCallback(
    (id: string) => agents.find((agent) => agent.id === id)?.name ?? id,
    [agents],
  );

  useEffect(() => {
    let live = true;
    Promise.all([listAgents(), listScripts()]).then(([agentAnswer, scriptAnswer]) => {
      if (!live) {
        return;
      }
      const failures: { agents?: Failure; scripts?: Failure } = {};
      if (isFailure(agentAnswer)) {
        failures.agents = agentAnswer;
      }
      if (isFailure(scriptAnswer)) {
        failures.scripts = scriptAnswer;
      }
      setReadFailures((current) => {
        const next = { ...current };
        for (const key of ['agents', 'scripts'] as const) {
          if (failures[key] === undefined) {
            delete next[key];
          } else {
            next[key] = failures[key];
          }
        }
        return next;
      });
      onReadFailure(escalatedFailure(Object.values(failures)));
      if (isFailure(agentAnswer)) {
        return;
      }
      const targets = agentAnswer.records.filter((agent) => agent.revokedAtEpochMillis === null);
      setAgents(targets);
      const stored = readStored<ReleaseForm>(LAST_FORM_KEY);
      const remembered = (props.initial?.targets ?? stored?.targets ?? []).filter((target) =>
        targets.some((agent) => agent.id === target.targetAgentId),
      );
      const first = targets[0];
      form.setFieldsValue({
        targets:
          remembered.length > 0
            ? remembered
            : first === undefined
              ? []
              : [{ targetAgentId: first.id, rootId: 'files', path: '' }],
        preScriptId:
          props.initial === undefined
            ? stored?.preScriptId
            : (props.initial.preScriptId ?? undefined),
        postScriptId:
          props.initial === undefined
            ? stored?.postScriptId
            : (props.initial.postScriptId ?? undefined),
      });
      setRecent(readStored<RecentTarget[]>(RECENT_TARGETS_KEY) ?? []);
      if (!isFailure(scriptAnswer)) {
        setScripts(scriptAnswer.records);
      }
    });
    return () => {
      live = false;
    };
  }, [form, onReadFailure, props.initial, readEpoch]);

  const read = useCallback(
    async (id: string): Promise<BuildReleaseView | null> => {
      const answer = await viewBuildRelease(props.config.id, props.run.id, id);
      if (releaseIdRef.current !== id) {
        return null;
      }
      if (isFailure(answer)) {
        setReadFailures((current) => ({ ...current, release: answer }));
        onReadFailure(escalatedFailure([answer]));
        return null;
      }
      setReadFailures((current) => {
        if (current.release === undefined) {
          return current;
        }
        const next = { ...current };
        delete next.release;
        return next;
      });
      onReadFailure(null);
      setRelease(answer);
      return answer;
    },
    [onReadFailure, props.config.id, props.run.id],
  );

  const retryReads = useCallback(() => {
    setReadEpoch((value) => value + 1);
    if (releaseIdRef.current !== null) {
      void read(releaseIdRef.current);
    }
  }, [read]);

  useEffect(() => {
    if (releaseId === null) {
      return undefined;
    }
    let timer: ReturnType<typeof setInterval> | undefined;
    let reading = false;
    let cancelled = false;
    const clearTimer = () => {
      if (timer !== undefined) {
        clearInterval(timer);
        timer = undefined;
      }
    };
    const poll = () => {
      if (cancelled || reading || document.visibilityState !== 'visible') {
        return;
      }
      reading = true;
      void read(releaseId)
        .then((answer) => {
          // A settled batch has nothing left to report: stop asking rather than polling behind a finished
          // modal for as long as the operator leaves it open.
          if (!cancelled && answer !== null && answer.status !== 'RUNNING') {
            clearTimer();
          }
        })
        .finally(() => {
          reading = false;
        });
    };
    poll();
    timer = setInterval(poll, RELEASE_POLL_MILLIS);
    return () => {
      cancelled = true;
      clearTimer();
    };
  }, [read, releaseId]);

  const appendTarget = useCallback(
    (target: RecentTarget) => {
      const current = form.getFieldValue('targets') ?? [];
      const already = current.some(
        (row: ReleaseTargetForm) =>
          row.targetAgentId === target.targetAgentId &&
          row.rootId === target.rootId &&
          row.path === target.path,
      );
      if (already) {
        return;
      }
      form.setFieldsValue({
        targets: [
          ...current,
          {
            targetAgentId: target.targetAgentId,
            rootId: target.rootId,
            path: target.path,
          },
        ],
      });
    },
    [form],
  );

  const onSubmit = useCallback(
    async (values: ReleaseForm) => {
      const targets = (values.targets ?? []).filter(
        (target) => target.targetAgentId && target.rootId && target.path,
      );
      const keys = targets.map(
        (target) => `${target.targetAgentId}\u0000${target.rootId}\u0000${target.path}`,
      );
      if (new Set(keys).size !== keys.length) {
        setDuplicateError(t('builds.release.duplicate'));
        return;
      }
      setDuplicateError(null);
      const request: BuildReleaseWrite = {
        targets: targets.map((target) => ({
          targetAgentId: target.targetAgentId,
          rootId: target.rootId,
          path: target.path,
          replaceExisting: target.replaceExisting === true,
        })),
        preScriptId: values.preScriptId,
        postScriptId: values.postScriptId,
      };
      setSubmitting(true);
      const answer = await startBuildRelease(props.config.id, props.run.id, request);
      setSubmitting(false);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      store(LAST_FORM_KEY, {
        targets: request.targets,
        preScriptId: request.preScriptId,
        postScriptId: request.postScriptId,
      });
      const used = request.targets.map<RecentTarget>((target) => ({
        targetAgentId: target.targetAgentId,
        agentName: agentName(target.targetAgentId),
        rootId: target.rootId,
        path: target.path,
      }));
      const merged = [...used, ...recent].filter(
        (target, index, all) =>
          all.findIndex(
            (other) =>
              other.targetAgentId === target.targetAgentId &&
              other.rootId === target.rootId &&
              other.path === target.path,
          ) === index,
      );
      const trimmed = merged.slice(0, RECENT_LIMIT);
      setRecent(trimmed);
      store(RECENT_TARGETS_KEY, trimmed);
      setReleaseId(answer.releaseId);
    },
    [agentName, onWriteFailure, props.config.id, props.run.id, read, recent],
  );

  const close = useCallback(() => {
    props.onDone();
    props.onClose();
  }, [props]);

  return (
    <Modal
      title={t('builds.release.title', {
        buildNo: props.run.buildNo ?? props.run.id.slice(0, 8),
      })}
      open
      width={860}
      onCancel={props.onClose}
      footer={releaseModalFooter({
        shaping: releaseId === null,
        submitting,
        onCancel: props.onClose,
        onSubmit: () => form.submit(),
        onClose: close,
      })}
    >
      <InlineFailures
        failures={[readFailures.agents, readFailures.scripts, readFailures.release]}
        onRetry={retryReads}
      />
      {releaseId === null ? (
        <Form form={form} layout="vertical" onFinish={onSubmit} disabled={submitting}>
          <ReleaseFormBody
            form={form}
            scripts={scripts}
            agents={agents}
            recent={recent}
            appendTarget={appendTarget}
            duplicateError={duplicateError}
            initialNotice={props.initial?.notice}
          />
        </Form>
      ) : (
        <ReleaseProgress release={release} agentName={agentName} />
      )}
    </Modal>
  );
}
