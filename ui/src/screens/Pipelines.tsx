// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Result } from 'antd';
import { DEFAULT_PAGE_SIZE } from '../api/api';
import { ScreenHead } from '../components/ScreenHead';
import { useHashRoute } from '../hooks/useHashRoute';
import { t } from '../i18n/i18n';
import { usePermissions } from '../permissions/PermissionProvider';
import { PipelineAdmission } from './pipeline/PipelineAdmission';
import { PipelineDefinitionDetail } from './pipeline/PipelineDefinitionDetail';
import { PipelineGrants } from './pipeline/PipelineGrants';
import { PipelineList } from './pipeline/PipelineList';
import { PipelineRunDetail } from './pipeline/PipelineRunDetail';
import { PipelineTemplates } from './pipeline/PipelineTemplates';
import { decodeListName, encodeListName, positiveSegment } from './pipeline/navigation';

export function PipelinesScreen() {
  const { segments, navigate } = useHashRoute('pipelines');
  const permissions = usePermissions();
  // The list keeps its filter/page in the fragment (`#/pipelines/list/2/10/release`), so opening a
  // definition and coming back does not rebuild an unfiltered first page. A plain `#/pipelines/<id>`
  // remains valid; the extra `list` segment only carries context when the operator came from a filtered
  // or paged list.
  const listRoute = segments[1] === 'list';
  const listCurrent = listRoute ? positiveSegment(segments[2], 1) : 1;
  const listSize = listRoute ? positiveSegment(segments[3], DEFAULT_PAGE_SIZE) : DEFAULT_PAGE_SIZE;
  const listName = listRoute ? decodeListName(segments[4]) : '';
  const listPrefix = listRoute ? `list/${listCurrent}/${listSize}/${encodeListName(listName)}` : '';
  const listContext = `list/${listCurrent}/${listSize}/${encodeListName(listName)}`;
  const runRoute = !listRoute && segments[1] === 'runs';
  const templateRoute = !listRoute && segments[1] === 'templates';
  const admissionRoute = !listRoute && segments[1] === 'admission';
  const grantsRoute = !listRoute && segments[1] === 'grants';
  const definitionId = runRoute
    ? (segments[2] ?? null)
    : listRoute
      ? (segments[5] ?? null)
      : (segments[1] ?? null);
  const runId = runRoute ? (segments[3] ?? null) : listRoute ? (segments[6] ?? null) : null;
  if (!permissions.loaded) {
    return null;
  }
  const denied = <Result status="403" title={t('permission.denied')} />;
  const head = <ScreenHead code="shell.code.pipelines" title="nav.pipelines" />;
  if (grantsRoute) {
    return permissions.can('MANAGE_PIPELINE_GRANTS') ? (
      <>
        {head}
        <PipelineGrants onBack={() => navigate('')} />
      </>
    ) : (
      denied
    );
  }
  if (templateRoute) {
    return permissions.can('READ_PIPELINE_DETAILS') ? (
      <>
        {head}
        <PipelineTemplates
          onBack={() => navigate('')}
          onOpenDefinition={(id) => navigate(listPrefix.length > 0 ? `${listPrefix}/${id}` : id)}
        />
      </>
    ) : (
      denied
    );
  }
  if (admissionRoute) {
    const allowed =
      permissions.permissions?.platformAdmin === true || permissions.can('MANAGE_PIPELINE_QUOTA');
    return allowed ? (
      <>
        {head}
        <PipelineAdmission onBack={() => navigate('')} />
      </>
    ) : (
      denied
    );
  }
  if (definitionId && runId) {
    return permissions.can('READ_PIPELINE_DETAILS') ? (
      <>
        {head}
        <PipelineRunDetail
          runId={runId}
          definitionId={definitionId}
          onBack={() =>
            navigate(listPrefix.length > 0 ? `${listPrefix}/${definitionId}` : definitionId)
          }
        />
      </>
    ) : (
      denied
    );
  }
  if (definitionId) {
    return permissions.can('READ_PIPELINE_DETAILS') ? (
      <>
        {head}
        <PipelineDefinitionDetail
          id={definitionId}
          onBack={() => navigate(listRoute ? listPrefix : '')}
          onOpen={(id) => navigate(listRoute ? `${listPrefix}/${id}` : id)}
          onRun={(id) =>
            navigate(
              listPrefix.length > 0
                ? `${listPrefix}/${definitionId}/${id}`
                : `runs/${definitionId}/${id}`,
            )
          }
        />
      </>
    ) : (
      denied
    );
  }
  return (
    <>
      {head}
      <PipelineList
        current={listCurrent}
        size={listSize}
        name={listName}
        listPrefix={listPrefix}
        listContext={listContext}
        onPageChange={(next, nextSize) =>
          navigate(`list/${next}/${nextSize}/${encodeListName(listName)}`, true)
        }
        onNameChange={(next) => navigate(`list/1/${listSize}/${encodeListName(next)}`, true)}
        onOpen={(id) => navigate(`${listContext}/${id}`)}
        onOpenRun={(definitionId, runId) => navigate(`${listContext}/${definitionId}/${runId}`)}
        onOpenTemplates={() => navigate('templates')}
        onOpenGrants={() => navigate('grants')}
        onOpenAdmission={() => navigate('admission')}
      />
    </>
  );
}
