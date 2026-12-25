// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Empty, Modal, Typography } from 'antd';
import { ReadableTable } from '../../components/ReadableTable';
import type { BuildConfigView } from '../../api/api';
import { t } from '../../i18n/i18n';
import { pickRunColumns } from './releaseColumns';
import { ReleaseModal } from './ReleaseModal';
import { ReleaseStepsDrawer } from './ReleaseStepsDrawer';
import { RollbackModal } from './RollbackModal';
import type { ReleasePanelModel } from './useReleasePanel';

export function ReleaseDialogs(props: { config: BuildConfigView; panel: ReleasePanelModel }) {
  const { config, panel } = props;
  return (
    <>
      <Modal
        title={t('builds.release.pickRun')}
        open={panel.pickerOpen}
        onCancel={() => panel.setPickerOpen(false)}
        footer={null}
      >
        <Typography.Paragraph type="secondary">
          {t('builds.release.pickRunHint')}
        </Typography.Paragraph>
        <ReadableTable
          tableUi={false}
          rowKey="id"
          size="small"
          pagination={false}
          reading={panel.releasable}
          emptyText={
            <Empty
              image={Empty.PRESENTED_IMAGE_SIMPLE}
              description={t('builds.release.pickEmpty')}
            />
          }
          columns={pickRunColumns((run) => {
            panel.setPickerOpen(false);
            panel.setFormFor({ run: { id: run.id, buildNo: run.buildNo } });
          })}
        />
      </Modal>

      {panel.stepsFor === null ? null : (
        <ReleaseStepsDrawer
          key={panel.stepsFor.id}
          config={config}
          runId={panel.stepsFor.runId}
          release={panel.stepsFor}
          agentName={panel.agentName}
          onClose={panel.closeSteps}
        />
      )}
      {panel.rollbackFor === null ? null : (
        <RollbackModal
          key={panel.rollbackFor.id}
          release={panel.rollbackFor}
          agentName={panel.agentName}
          onClose={() => panel.setRollbackFor(null)}
          onDone={panel.retryReads}
        />
      )}
      {panel.formFor === null ? null : (
        <ReleaseModal
          key={`${panel.formFor.run.id}:${panel.formFor.initial?.targets.length ?? 0}`}
          config={config}
          run={panel.formFor.run}
          initial={panel.formFor.initial}
          onClose={() => panel.setFormFor(null)}
          onDone={panel.retryReads}
        />
      )}
    </>
  );
}
