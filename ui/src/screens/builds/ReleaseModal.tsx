// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Form, Modal } from 'antd';
import type { BuildConfigView } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { t } from '../../i18n/i18n';
import { ReleaseFormBody } from './ReleaseFormBody';
import { ReleaseProgress, releaseModalFooter } from './ReleaseProgress';
import type { ReleasePrefill, ReleaseRun } from './releaseModalModel';
import { useReleaseModal } from './useReleaseModal';

export type { ReleasePrefill, ReleaseRun } from './releaseModalModel';

/**
 * Ships one succeeded run's artifacts to one or more managed agents.
 *
 * <p>The targets are rows rather than one machine because the release is multi-machine: every row is an agent, a root and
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
  initial?: ReleasePrefill | undefined;
  onClose: () => void;
  onDone: () => void;
}) {
  const modal = useReleaseModal(props.config.id, props.run.id, props.initial);
  const { form, agents, scripts, recent, releaseId, release, submitting, duplicateError } = modal;

  const close = () => {
    props.onDone();
    props.onClose();
  };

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
        failures={[
          modal.readFailures.agents,
          modal.readFailures.scripts,
          modal.readFailures.release,
        ]}
        onRetry={modal.retryReads}
      />
      {releaseId === null ? (
        <Form form={form} layout="vertical" onFinish={modal.onSubmit} disabled={submitting}>
          <ReleaseFormBody
            form={form}
            scripts={scripts}
            agents={agents}
            recent={recent}
            appendTarget={modal.appendTarget}
            duplicateError={duplicateError}
            initialNotice={props.initial?.notice}
          />
        </Form>
      ) : (
        <ReleaseProgress release={release} agentName={modal.agentName} />
      )}
    </Modal>
  );
}
