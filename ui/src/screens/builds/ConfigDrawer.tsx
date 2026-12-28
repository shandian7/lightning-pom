// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Drawer, Form } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  createBuildConfig,
  isFailure,
  unreachableFailure,
  updateBuildConfig,
  type BuildConfigView,
  type BuildConfigWrite,
  type BuildRepositoryView,
} from '../../api/api';
import { useReporter } from '../../components/FailureReporter';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';
import { parseArtifactPaths } from './constants';
import { ConfigFormFields } from './ConfigFormFields';
import { initialFor, snapshot, type ConfigForm } from './configDrawerModel';

/**
 * One configuration's form. It owns the request and the two shapes: a shell build has a command and no
 * container fields, a container build the reverse. The optimistic snapshot is the row the operator read, so a
 * second editor's write in between is answered with the conflict the control plane decides, not a silent
 * overwrite.
 */
export function ConfigDrawer(props: {
  config: BuildConfigView | 'new';
  repositories: BuildRepositoryView[];
  onClose: () => void;
  onSaved: (config: BuildConfigView) => void;
}) {
  const writeFailure = useLocalWriteFailure(useReporter(), 'build-config-write');
  const [saving, setSaving] = useState(false);
  const [form] = Form.useForm<ConfigForm>();
  // Both parents mount this drawer only while editing/creating, so the opening row is the baseline.
  const [initialValues] = useState(() => initialFor(props.config, props.repositories));
  const [draft, setDraft] = useState<Partial<ConfigForm> | null>(null);
  const type = draft?.type ?? (props.config === 'new' ? 'SHELL' : props.config.type);
  const repositoryId = draft?.repositoryId;
  const svn =
    props.repositories.find((repository) => repository.id === repositoryId)?.kind === 'SVN';

  // `initialValues` is consumed by Form.Item registration; writing the snapshot explicitly first makes
  // the whole baseline available even when this effect runs before the conditional fields have mounted.
  useEffect(() => {
    form.setFieldsValue(initialValues);
    setDraft(form.getFieldsValue(true));
  }, [form, initialValues]);

  // An SVN row is a shell build and its ref is HEAD or a revision: swap the two defaults the form writes
  // for the other protocol, and never leave a container type selected where the control plane would refuse it.
  useEffect(() => {
    if (svn) {
      if (form.getFieldValue('type') !== 'SHELL') {
        form.setFieldValue('type', 'SHELL');
      }
      if (form.getFieldValue('branch') === 'main') {
        form.setFieldValue('branch', 'HEAD');
      }
    } else if (form.getFieldValue('branch') === 'HEAD') {
      form.setFieldValue('branch', 'main');
    }
    // Publish both the initial backfill and the protocol-driven branch/type correction. Without this,
    // the first render has no snapshot and an automatic main -> HEAD rewrite could be omitted from dirty.
    setDraft(form.getFieldsValue(true));
  }, [svn, form]);

  const dirty = draft !== null && snapshot(draft) !== snapshot(initialValues);
  const requestClose = useDirtyClose(dirty, props.onClose);

  const onSubmit = useCallback(
    async (values: ConfigForm) => {
      const artifactPaths = parseArtifactPaths(values.artifactPaths);
      if (artifactPaths.length === 0) {
        writeFailure.note({
          kind: 'unknown',
          code: null,
          message: { key: 'builds.configs.needArtifacts' },
          detail: { key: 'common.noRequestSent' },
        });
        return;
      }
      const request: BuildConfigWrite = {
        name: values.name,
        repositoryId: values.repositoryId,
        branch: values.branch,
        type: values.type,
        artifactPaths,
        retentionDays: values.retentionDays,
        ...(values.scheduleCron?.trim() ? { scheduleCron: values.scheduleCron.trim() } : {}),
        newCommitOnly: values.newCommitOnly === true,
        ...(values.type === 'SHELL' && values.buildCommand !== undefined
          ? { buildCommand: values.buildCommand }
          : {}),
        ...(values.type === 'DOCKER' && values.dockerfile !== undefined
          ? { dockerfile: values.dockerfile }
          : {}),
        ...(values.type === 'DOCKER' && values.imageTag !== undefined
          ? { imageTag: values.imageTag }
          : {}),
      };
      setSaving(true);
      try {
        const answer =
          props.config === 'new'
            ? await createBuildConfig(request)
            : await updateBuildConfig(props.config.id, {
                ...request,
                updatedAtEpochMillis: props.config.updatedAtEpochMillis,
              });
        if (isFailure(answer)) {
          writeFailure.note(answer);
          return;
        }
        writeFailure.note(null);
        props.onSaved(answer);
      } catch (cause) {
        writeFailure.note(unreachableFailure(cause));
      } finally {
        setSaving(false);
      }
    },
    [props, writeFailure.note],
  );

  return (
    <Drawer
      title={t(props.config === 'new' ? 'builds.configs.create' : 'builds.configs.edit')}
      open
      size={640}
      onClose={requestClose}
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      <ConfigFormFields
        form={form}
        initialValues={initialValues}
        saving={saving}
        repositories={props.repositories}
        svn={svn}
        type={type}
        onDraft={setDraft}
        onFinish={(values) => void onSubmit(values)}
        onCancel={requestClose}
      />
    </Drawer>
  );
}
