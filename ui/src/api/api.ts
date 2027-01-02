// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The operator API's facade.
 *
 * <p>The boundary and the contract's vocabulary live in `core.ts`; each screen domain keeps its own routes,
 * request records and answer types in the module named after it, and this file is the one path the screens
 * import (`./api`). A domain that moves behind the facade leaves this list as the only thing to update, and
 * `barrel.test.ts` holds every re-export here to the module that owns it - a name that is dropped from this
 * file is a screen that stops compiling, not a runtime difference nobody notices.
 */

export {
  DEFAULT_PAGE_SIZE,
  codedKeysAreContractCodes,
  contractCodesAreMappedOrRegistered,
  filterPathsAreOutsideTheGeneratedRoutes,
  isFailure,
  locallyEmittedCodesAreOutsideTheScannedShape,
  protocolCodesAreMappedOrRegistered,
  takeCsrfKey,
  unreachableFailure,
} from './core';
export type { Failure, FailureKind, Page } from './core';

export {
  readLoginTenants,
  readOidcStatus,
  readSession,
  rotatePassword,
  signIn,
  signOut,
  verifyMfaCode,
} from './session';
export type {
  LoginTenant,
  LoginTenantsView,
  MfaChallenge,
  OidcStatus,
  Principal,
  SignInCredentials,
} from './session';

export {
  abortCommand,
  createEnrollmentCode,
  dispatchCommand,
  getCommandRun,
  listAgents,
  listRunningCommands,
  readAgent,
  readFiledInstruction,
  revokeAgent,
} from './agents';
export type {
  AbortAnswer,
  Agent,
  CreatedEnrollmentCode,
  FiledInstruction,
  FiledInstructionState,
  RunningCommand,
  RunningCommandsPage,
} from './agents';
export type { CommandRun, CommandRunAccepted, CommandRunStatus } from './runs';
export { isTerminal } from './runs';

export {
  cancelCommandBatch,
  dispatchCommandBatch,
  getCommandBatch,
  listCommandBatches,
} from './commandBatches';
export type {
  CommandBatchAccepted,
  CommandBatchDispatch,
  CommandBatchStatus,
  CommandBatchTarget,
  CommandBatchTargetState,
  CommandBatchView,
} from './commandBatches';

export {
  admitPipelineQueueItem,
  approvePipelineApproval,
  approvePipelineGrant,
  approvePipelineStage,
  cancelPipelineRun,
  copyPipeline,
  createPipeline,
  createPipelineChain,
  createPipelineGrant,
  createPipelineTemplate,
  deletePipeline,
  deletePipelineChain,
  deletePipelineCron,
  deletePipelineHook,
  deletePipelineTemplate,
  downloadPipelineArtifact,
  expirePipelineQueueItem,
  exportPipelineDefinition,
  getPipeline,
  getPipelineGraph,
  getPipelineLogs,
  getPipelineManifest,
  getPipelineRevision,
  getPipelineRun,
  isCrossTenantRunView,
  getPipelineTemplate,
  importPipelineDefinition,
  instantiatePipelineTemplate,
  listPipelineArtifacts,
  listPipelineChainEvents,
  listPipelineChainEventsForChain,
  listPipelineConcurrencyPolicies,
  listPipelineGrants,
  listPipelineQueue,
  listPipelineChains,
  listPipelineRevisions,
  listPipelineRuns,
  listPipelineStages,
  listPipelineTemplateShares,
  listPipelineTemplates,
  listPipelineTriggers,
  listPipelines,
  pausePipelineRun,
  rerunPipeline,
  rejectPipelineApproval,
  rejectPipelineStage,
  resumePipelineRun,
  restorePipelineRevision,
  retryPipeline,
  retryPipelineStage,
  approvePipelineTemplateShare,
  createPipelineTemplateShare,
  revokePipelineGrant,
  revokePipelineTemplateShare,
  rotatePipelineHookSecret,
  savePipelineAsTemplate,
  savePipelineCron,
  savePipelineHook,
  setPipelineEnabled,
  simulatePipeline,
  startPipeline,
  updatePipeline,
  updatePipelineChain,
  updatePipelineConcurrencyPolicy,
  updatePipelineTemplate,
  upgradePipelineFormat,
  validatePipeline,
} from './pipeline';
export type {
  PipelineApprovalView,
  PipelineApprovalVoteView,
  PipelineArtifactView,
  PipelineCancelOutcome,
  PipelineCancelView,
  PipelineChainEventState,
  PipelineChainEventView,
  PipelineChainOnBusy,
  PipelineGrantDirection,
  PipelineGrantScope,
  PipelineGrantView,
  PipelineGrantWrite,
  PipelineChainOnStatus,
  PipelineChainView,
  PipelineChainWrite,
  PipelineApprovalPolicy,
  PipelineConcurrency,
  PipelineConcurrencyPolicyView,
  PipelineConcurrencyPolicyWrite,
  PipelineConcurrencyScope,
  CrossTenantRunView,
  PipelineDefinitionDraft,
  PipelineDefinitionOptions,
  PipelineDefinitionSnapshot,
  PipelineDefinitionSummaryView,
  PipelineDefinitionView,
  PipelineDependency,
  PipelineExecutionMode,
  PipelineExportFile,
  PipelineFailurePolicy,
  PipelineGraphEdge,
  PipelineGraphNode,
  PipelineGraphView,
  PipelineJoin,
  PipelineLogEntry,
  PipelineLogView,
  PipelineManifestEntry,
  PipelineManifestView,
  PipelineMatrix,
  PipelineOutput,
  PipelineParameter,
  PipelineQueueItemState,
  PipelineQueueItemView,
  PipelineQueueState,
  PipelineQueueSubjectType,
  PipelineReleaseTargetConfig,
  PipelineRepeat,
  PipelineRetry,
  PipelineRevisionView,
  PipelineRunAccepted,
  PipelineRunHistoryView,
  PipelineRunIf,
  PipelineRunStatus,
  PipelineRunSummaryView,
  PipelineRunView,
  PipelineStageConfig,
  PipelineStageDefinitionView,
  PipelineStageKind,
  PipelineStageRowRole,
  PipelineStageRetryAccepted,
  PipelineStageStatus,
  PipelineStageView,
  PipelineStageWrite,
  PipelineSimulationRequest,
  PipelineSimulationView,
  PipelineSubPipeline,
  PipelineTemplatePortableStageConfig,
  PipelineTemplatePortableView,
  PipelineTemplateResourceBinding,
  PipelineTemplateResourceType,
  PipelineTemplateShareScope,
  PipelineTemplateShareState,
  PipelineTemplateShareView,
  PipelineTemplateShareWrite,
  PipelineTemplateStageView,
  PipelineTemplateSummaryView,
  PipelineTemplateUpdate,
  PipelineTemplateView,
  PipelineTemplateWrite,
  PipelineTriggerConfiguration,
  PipelineTriggerKind,
  PipelineTriggerSource,
  PipelineTriggerView,
  PipelineValidationResult,
  PipelineValueType,
  PipelineWrite,
} from './pipeline';

export { readAuditHealth, readAuditPage, readAuditTail } from './audit';
export type { AuditEntry, AuditHealth, AuditPage, AuditTailPage } from './audit';

export { importIpGeo, readIpGeo, refreshIpGeo } from './ipGeo';
export type { IpGeoStatusView } from './ipGeo';

export {
  createMonitorItem,
  deleteMonitorItem,
  listMonitorChecks,
  listMonitorItems,
  listMonitorNotifications,
  updateMonitorItem,
} from './monitoring';
export type {
  MonitorCheckView,
  MonitorItemSpecView,
  MonitorItemView,
  MonitorKind,
  MonitorNotificationView,
  MonitorStateView,
  MonitorStatusValue,
} from './monitoring';

export {
  clearServiceLogs,
  createService,
  deleteService,
  listServices,
  readServiceLogs,
  restartService,
  startService,
  stopService,
  updateService,
} from './services';
export type {
  ServiceActualState,
  ServiceHealth,
  ServiceLogView,
  ServiceProbeKind,
  ServiceRestartPolicy,
  ServiceRunMode,
  ServiceRuntimeView,
  ConstantServiceView,
  ServiceWrite,
} from './services';

export {
  browseAgentFiles,
  listAgentFileRoots,
  readAgentFileText,
  MAX_LIST_ENTRIES,
} from './fileBrowser';
export type { AgentFileText, FileEntry, FileListing } from './fileBrowser';

export {
  agentUpgradeTarget,
  listAgentUpgrades,
  listOpsUpgrades,
  opsAgents,
  precheckAgentUpgrade,
  startAgentUpgrade,
} from './agentUpgrades';
export type { AgentUpgrade, AgentUpgradeTarget, UpgradeAgent } from './agentUpgrades';

export { checkUpdates, listUpgradeJobs, startPlatformUpgrade } from './updates';
export type {
  AgentUpdateView,
  PlatformUpdateView,
  ReleaseInfoView,
  UpdateCheckView,
  UpdateStatus,
  UpgradeJobView,
} from './updates';

export { deleteAgentLabel, listAgentLabels, setAgentLabel } from './agentLabels';
export type { AgentLabel } from './agentLabels';

export { readUsage } from './usage';
export type { UsageCurrent, UsageDay, UsageView } from './usage';

export { readMetricHistory } from './metrics';
export type {
  MetricHistoryView,
  MetricKind,
  MetricPointView,
  MetricStep,
  MetricValueView,
} from './metrics';

export { readOpsSummary, readOpsWatch } from './ops';
export type { OpsSummary, OpsWatch } from './ops';

export { cancelTransfer, listTransfers, pullFile, pushFile } from './transfers';
export type { CancelTransferAnswer, PushAnswer, TransferRow } from './transfers';

export {
  cancelExec,
  closeExecInput,
  containerAction,
  createRegistry,
  deleteRegistry,
  inputExec,
  listContainers,
  listImages,
  listNetworks,
  listRegistries,
  listVolumes,
  openExec,
  openLogStream,
  parseLogLine,
  pullImage,
  readPull,
  removeImage,
  viewExec,
} from './docker';
export type {
  ContainerAction,
  ContainerView,
  ExecAccepted,
  ExecChunk,
  ExecView,
  ImageView,
  LogStreamEvent,
  NetworkView,
  PullAccepted,
  PullView,
  RegistryView,
  VolumeView,
} from './docker';

export {
  createSwarmService,
  initSwarm,
  joinSwarm,
  leaveSwarm,
  listSwarmNodes,
  listSwarmServices,
  listSwarmTasks,
  openSwarmLogStream,
  removeSwarmNode,
  removeSwarmService,
  updateSwarmNode,
  updateSwarmService,
  updateSwarmServiceImage,
} from './swarm';
export type {
  SwarmNodeView,
  SwarmServicePolicy,
  SwarmServiceSpec,
  SwarmServiceUpserted,
  SwarmServiceView,
  SwarmTaskView,
} from './swarm';

export {
  createBackup,
  createCertificate,
  deleteBackup,
  deleteCertificate,
  listBackups,
  listCertificates,
  restoreBackup,
  systemConfig,
  systemInfo,
  updateSystemConfig,
} from './system';
export type {
  SystemBackup,
  SystemCertificate,
  SystemInfo,
} from './system';

export {
  createAlertChannel,
  createAlertRule,
  deleteAlertChannel,
  deleteAlertRule,
  listAlertChannels,
  listAlertDeliveries,
  listAlertEvents,
  listAlertRules,
  previewAlertRule,
  readAlertSummary,
  resendAlertDelivery,
  silenceAlertRule,
  testAlertChannel,
  updateAlertChannel,
  updateAlertRule,
} from './alerts';
export type {
  AlertChannelView,
  AlertDeliveryView,
  AlertEventView,
  AlertRuleParams,
  AlertRuleView,
  AlertSummary,
  PageOf,
} from './alerts';

export {
  ACCOUNT_CREATE_ACTION,
  BOOTSTRAP_ACTION,
  PASSWORD_RESET_ACTION,
  beginMfaEnrollment,
  beginOidcBind,
  confirmMfaEnrollment,
  disableMfa,
  readOwnEvents,
  readOwnMfa,
} from './me';
export type { MfaEnrollment, MfaStatus, OidcBindStart, OwnEvent, OwnTrail } from './me';
export { listMenus, readPermissions } from './permissions';
export type { MenuView, PermissionView } from './permissions';

export {
  MIN_PASSWORD_LENGTH,
  TENANT_ROLES,
  acceptInvitation,
  createInvitation,
  createRole,
  createTenant,
  createUser,
  deleteRole,
  evictSession,
  grantMembership,
  listFormerMembers,
  listInvitations,
  listMembers,
  listOwnTenants,
  readTenantSelfServe,
  listSessions,
  resetMemberMfa,
  resetMemberPassword,
  assignMemberRoles,
  listPlatformTenants,
  listRoles,
  readMemberRoles,
  revokeInvitation,
  revokeMembership,
  selectTenant,
  setAccountStatus,
  unbindMemberOidc,
  updateRole,
} from './tenants';
export type {
  CreateRoleBody,
  CreatedInvitation,
  CreatedUser,
  FormerMember,
  FormerMembers,
  Invitation,
  Member,
  MemberRolesView,
  MembershipGrant,
  OperatorSession,
  PlatformTenantView,
  RoleScopeBody,
  RoleView,
  RoleWriteBody,
  TenantOption,
  TenantSelfServeView,
  TenantView,
  UpdateRoleBody,
} from './tenants';

export {
  chmodAssetEntry,
  compressAssetFiles,
  createAsset,
  deleteAsset,
  deleteAssetEntry,
  downloadAssetFile,
  extractAssetFile,
  listAssetFiles,
  listAssets,
  mkdirAssetDirectory,
  probeAsset,
  readAsset,
  readAssetFileText,
  renameAssetEntry,
  resetAssetHostKey,
  terminalTicket,
  updateAsset,
  uploadAssetFile,
  writeAssetFileText,
} from './assets';
export type {
  AssetAuthType,
  AssetExtractReport,
  AssetFileEntry,
  AssetFileType,
  AssetListing,
  AssetTextFile,
  AssetView,
  AssetWrite,
  AssetWritten,
  ProbeAnswer,
  TerminalTicketAnswer,
} from './assets';

export {
  createScript,
  createScriptTrigger,
  deleteScript,
  getScriptRun,
  listScriptRuns,
  listScriptTriggers,
  isScriptFailure,
  listScripts,
  readScript,
  revokeScriptTrigger,
  runScript,
  updateScript,
} from './scripts';
export type {
  ScriptDeleteAnswer,
  ScriptKind,
  ScriptRunRequest,
  ScriptRunResult,
  ScriptRunRow,
  ScriptRunStatus,
  ScriptTriggerCreated,
  ScriptTriggerRevoked,
  ScriptTriggerState,
  ScriptTriggerView,
  ScriptTriggerWrite,
  ScriptView,
  ScriptWrite,
} from './scripts';

export { deleteTenantVariable, listTenantVariables, setTenantVariable } from './variables';
export type {
  TenantVariableDeleted,
  TenantVariableView,
  TenantVariableWrite,
} from './variables';

export {
  cancelBuildRun,
  clearBuildHook,
  createBuildConfig,
  createBuildRepository,
  deleteBuildConfig,
  deleteBuildRepository,
  listBuildConfigs,
  listBuildReleaseSteps,
  listBuildReleaseRollbacks,
  listBuildReleases,
  listBuildRepositories,
  listBuildRuns,
  listConfigBuildReleases,
  readBuildConfig,
  repositoryUrl,
  repositoryUsername,
  rollbackBuildRelease,
  setBuildHook,
  startBuildRelease,
  startBuildRun,
  updateBuildConfig,
  cancelBuildRelease,
  viewBuildRelease,
  viewBuildRun,
} from './builds';
export type {
  BuildChunk,
  BuildConfigView,
  BuildConfigWrite,
  BuildReleaseTargetView,
  BuildReleaseTargetWrite,
  BuildReleaseRollbackView,
  BuildReleaseView,
  BuildReleaseWrite,
  BuildReleaseStepView,
  BuildRepositoryView,
  BuildRepositoryWrite,
  BuildRunStatus,
  BuildRunSummary,
  BuildRunView,
  BuildType,
  ReleaseRollbackStatus,
  ReleaseStatus,
  ReleaseStepKind,
  ReleaseStepStatus,
  RepositoryKind,
  StartedRelease,
  StartedRun,
  SvnDepth,
} from './builds';

export { listMcpClients, registerMcpClient, revokeMcpClient, testMcpClient } from './mcp';
export type { McpClientRegistration, McpClientTest, McpClientView } from './mcp';

export {
  createMcpServer,
  deleteMcpServer,
  getMcpServer,
  listMcpServerTools,
  listMcpServers,
  listSelectableMcpServers,
  reviewMcpTool,
  syncMcpServerTools,
  testMcpServer,
  updateMcpServer,
} from './mcpServers';
export type {
  McpConnectionCategory,
  McpConnectionTestView,
  McpRiskClass,
  McpReviewStatus,
  McpSelectableServer,
  McpSelectableServerView,
  McpServerBody,
  McpServerListFilters,
  McpServerPage,
  McpServerTransport,
  McpServerView,
  McpToolListFilters,
  McpToolPage,
  McpToolReviewBody,
  McpToolSyncResult,
  McpToolView,
} from './mcpServers';

export {
  archiveKbDataset,
  createKbDataset,
  deleteKbDocument,
  ingestKbDocument,
  listKbChunks,
  listKbDatasets,
  listKbDocuments,
  searchKb,
  updateKbDataset,
} from './kb';
export type { KbChunkView, KbDatasetView, KbDocumentView, KbHitView, KbSearchView } from './kb';

export {
  checkAiProvider,
  createAiModel,
  createAiProvider,
  deleteAiCredential,
  deleteAiModel,
  deleteAiProvider,
  listAiModels,
  listAiProviders,
  parseSseBuffer,
  putAiCredential,
  putAiPreference,
  readAiConfig,
  sortAiModels,
  sortAiProviders,
  streamAiChat,
  updateAiModel,
  updateAiProvider,
} from './ai';
export type {
  AiChatBody,
  AiCheckCategory,
  AiCheckView,
  AiConfigSource,
  AiConfigView,
  AiMessage,
  AiModelBody,
  AiModelType,
  AiModelView,
  AiPreferenceBody,
  AiProviderBody,
  AiProviderView,
  AiSseEvent,
  AiChatStreamOptions,
  KbSourceEvent,
  KbTraceEvent,
  McpToolTraceEvent,
  ParsedSseBuffer,
} from './ai';
