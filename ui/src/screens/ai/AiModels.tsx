// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Flex } from 'antd';
import { InlineFailures } from '../../components/InlineFailures';
import { AiModelDialog } from './AiModelDialog';
import { useAiModelColumns } from './aiModelColumns';
import { AiProviderDetailCard } from './AiProviderDetailCard';
import { AiProviderDialog } from './AiProviderDialog';
import { AiProviderListCard } from './AiProviderListCard';
import { useAiModels } from './useAiModels';

/**
 * AI model settings screen: provider list, selected provider's credential and model table, and the two
 * edit dialogs. State and operations live in `useAiModels`, the table columns in `useAiModelColumns`,
 * and the layout regions in their own components.
 */
export function AiModels(props: {
  platformAdmin: boolean;
  canManageTenantModels: boolean;
  onChanged: () => Promise<void>;
}) {
  const state = useAiModels(props);
  const {
    providers,
    filteredProviders,
    selectedId,
    setSelectedId,
    search,
    setSearch,
    loading,
    readFailure,
    writeFailure,
    setWriteFailure,
    busy,
    notice,
    setNotice,
    credentialKey,
    setCredentialKey,
    check,
    providerEditor,
    setProviderEditor,
    modelEditor,
    setModelEditor,
    modalError,
    modelSeed,
    modelTypeFilter,
    setModelTypeFilter,
    providerForm,
    modelForm,
    presetChoice,
    setPageNo,
    setPageSize,
    providerSearchRef,
    searchEditable,
    setSearchEditable,
    sorted,
    selected,
    providerModels,
    candidatePresets,
    page,
    reload,
    runWrite,
    moveProvider,
    toggleProvider,
    togglePlatformModel,
    changePreference,
    saveCredential,
    testCredential,
    openProvider,
    applyPreset,
    submitProvider,
    openModel,
    submitModel,
  } = state;

  const columns = useAiModelColumns({
    platformAdmin: props.platformAdmin,
    canManageTenantModels: props.canManageTenantModels,
    busy,
    providerModels,
    togglePlatformModel,
    changePreference,
    moveModel: state.moveModel,
    openModel,
    runWrite,
    setNotice,
  });

  return (
    <Flex vertical gap={12}>
      <InlineFailures
        failures={[readFailure, writeFailure]}
        onRetry={() => {
          setWriteFailure(null);
          void reload();
        }}
      />
      {notice !== null ? (
        <Alert type="success" showIcon closable title={notice} onClose={() => setNotice(null)} />
      ) : null}
      <div className="lp-ai-config-grid">
        <AiProviderListCard
          providers={providers}
          filteredProviders={filteredProviders}
          selectedId={selectedId}
          loading={loading}
          platformAdmin={props.platformAdmin}
          search={search}
          searchEditable={searchEditable}
          searchRef={providerSearchRef}
          onRefresh={reload}
          onAddProvider={() => openProvider(null)}
          onSelect={setSelectedId}
          onSearchChange={setSearch}
          onSearchEditableChange={setSearchEditable}
        />
        <AiProviderDetailCard
          selected={selected}
          sorted={sorted}
          platformAdmin={props.platformAdmin}
          canManageTenantModels={props.canManageTenantModels}
          busy={busy}
          columns={columns}
          page={page}
          loading={loading}
          credentialKey={credentialKey}
          check={check}
          candidatePresets={candidatePresets}
          modelTypeFilter={modelTypeFilter}
          runWrite={runWrite}
          onToggleProvider={toggleProvider}
          onMoveProvider={moveProvider}
          onOpenProvider={openProvider}
          onCredentialKeyChange={setCredentialKey}
          onSaveCredential={saveCredential}
          onTestCredential={testCredential}
          onModelTypeFilterChange={setModelTypeFilter}
          onPageChange={(current, size) => {
            setPageNo(current);
            setPageSize(size);
          }}
          onOpenModel={openModel}
          onNotice={setNotice}
        />
      </div>
      <AiProviderDialog
        editor={providerEditor}
        sortedCount={sorted.length}
        form={providerForm}
        presetChoice={presetChoice}
        busy={busy}
        error={modalError}
        onApplyPreset={applyPreset}
        onCancel={() => setProviderEditor(undefined)}
        onSubmit={submitProvider}
      />
      <AiModelDialog
        editor={modelEditor}
        seed={modelSeed}
        selectedId={selected?.id}
        providerModelsCount={providerModels.length}
        sorted={sorted}
        form={modelForm}
        busy={busy}
        error={modalError}
        onCancel={() => setModelEditor(undefined)}
        onSubmit={submitModel}
      />
    </Flex>
  );
}
