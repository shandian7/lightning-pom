// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

// ui/src 的文案（English）。命名空间：app, chart, common, enum, failure, nav, permission, reconnect, result, shell。
// 键必须与同目录的 messages-zh.ts 一一对应，改这里请同步另一份。

export const commonEn = {
  'nav.alerts': 'Alert center',
  'app.title': 'LightningPom Console',
  'app.subtitle': 'Operator interface',
  'app.tagline':
    'A self-hosted operations platform: one control plane for machines, scripts, builds and alerts.',
  'app.gateArt':
    'An isometric drawing of the LightningPom architecture: the control plane at the upper right, holding sessions to the machine rack and to the independent build runner; the build bay at the lower left and the operator console below.',
  // Station labels are roles in the system, not module names.
  'app.station.console': 'Console',
  'app.station.machines': 'Machines',
  'app.station.builds': 'Builds',
  'app.signinHint': 'Sign in to manage machines, scripts and builds.',
  'app.station.plane': 'Control plane',
  'app.station.audit': 'Audit',
  'app.loadingScreen': 'Loading this screen…',
  'app.checkingSession': 'Confirming the current session…',
  'app.theme.light': 'Light',
  'app.theme.dark': 'Dark',
  'app.openMenu': 'Open the navigation menu',
  'nav.system': 'System settings',
  'nav.label': 'Primary navigation',
  'nav.skipToContent': 'Skip to main content',
  'nav.drawerTitle': 'Navigation menu',
  'nav.resize': 'Resize navigation',
  'nav.collapseRail': 'Collapse navigation',
  'nav.expandRail': 'Expand navigation',
  'nav.account': 'My account',
  'nav.upgrades': 'Upgrade center',
  'nav.group.ops': 'Nodes & monitoring',
  'nav.group.ai': 'AI capabilities',
  'nav.group.delivery': 'Build & release',
  'nav.group.platform': 'System management',
  'nav.ai': 'AI assistant',
  'nav.mcp': 'MCP access',
  'nav.kb': 'Operations knowledge',
  'nav.agents': 'Agent nodes',
  'nav.assets': 'SSH assets',
  'nav.scripts': 'Scripts',
  'nav.audit': 'Audit & operations',
  'nav.me': 'My account',

  'shell.mountMissing': 'The operator interface mount point lightningpom-shell was not found',
  'shell.code.home': 'OVERVIEW',
  'shell.code.agents': 'AGENTS',
  'shell.code.assets': 'ASSETS',
  'shell.code.scripts': 'SCRIPTS',
  'shell.code.builds': 'BUILDS',
  'shell.code.pipelines': 'PIPELINES',
  'shell.code.alerts': 'ALERTS',
  'shell.code.upgrades': 'UPGRADES',
  'shell.code.system': 'SYSTEM',
  'shell.code.me': 'ACCOUNT',
  'shell.code.audit': 'AUDIT',
  'shell.code.registries': 'REGISTRIES',
  'shell.code.org': 'ORG',
  'shell.code.ai': 'AI',
  'shell.code.mcp': 'MCP',
  'shell.code.kb': 'KNOWLEDGE',

  'common.refresh': 'Refresh',
  'common.actions': 'Actions',
  'common.more': 'More',
  'common.loading': 'Loading',
  'common.save': 'Save',
  'common.edit': 'Edit',
  'common.delete': 'Delete',
  'common.undo': 'Undo',
  'common.redo': 'Redo',
  'common.readAt': 'Data as of {at}',
  'common.readStale': 'May be stale · data as of {at}',
  'common.name': 'Name',
  'common.version': 'Version',
  'common.status': 'State',
  'common.lastHeartbeat': 'Last heartbeat',
  'common.enrolledAt': 'Enrolled at',
  'common.active': 'Enrolled',
  'common.revoked': 'Revoked',
  'common.revokedAt': 'Revoked {at}',
  'common.detail': 'Detail',
  'common.digest': 'Digest',
  'common.bytes': 'Bytes',
  'common.truncated':
    'The list exceeds the control plane cap and is only partially shown; narrow the scope.',
  'common.truncatedCount': 'Showing {shown} of {total}',
  'common.loadMore': 'Load more',
  'common.all': 'All',
  'common.add': 'Add',
  // Cancel-wording rule: destructive or hard-to-reverse confirmations say "Think again"; every other
  // cancellation says "Cancel". Create-style buttons say "New X" (a resource from nothing), append-style
  // ones say "Add X" (a member into an existing collection).
  'common.cancel': 'Cancel',
  'common.discardTitle': 'This edit is not saved',
  'common.discardBody': 'Leaving now discards unsaved changes; are you sure?',
  'common.discardOk': 'Discard changes',
  'common.copy': 'Copy',
  'common.download': 'Download',
  'common.close': 'Close',
  'common.clearFilter': 'Clear filter',
  'common.rethink': 'Think again',
  'common.empty': '(empty)',
  'common.noRequestSent': 'No request was sent',
  'common.loadingAgents': 'Fetching the machine list…',
  'common.noAgents': 'No machine has been enrolled in this tenant yet',
  'common.commandId': 'Command id',
  'failure.boundary.title': 'This screen failed to render',
  'failure.boundary.body':
    'The control plane may answer a different shape now, or the console itself hit an error; reload, and if it happens again check the browser console.',
  'failure.boundary.reload': 'Reload',
  'failure.boundary.retry': 'Retry this screen',
  'failure.unreachable': 'The control plane did not answer; check that it is running',
  'reconnect.title': 'The control plane is restarting or upgrading; reconnecting…',
  'reconnect.detail':
    'This page picks up where it left off once the console answers again; no refresh needed.',
  'failure.badRequest': 'This request is not shaped correctly',
  'failure.credentials': 'Wrong password, or this session is not signed in',
  'failure.forbidden': 'This account cannot do that in the current tenant',
  'failure.throttled': 'Too many requests; try again in a moment',
  'failure.noAgentSession': 'That machine has no active session right now',
  'failure.unavailable': 'The service is temporarily unavailable; try again shortly',
  'failure.status':
    'The control plane answered {status}. Refresh and retry; if it keeps happening, note the time and this code for an administrator',
  'failure.csrfDetail':
    'The CSRF token in this session does not pair with the control plane; submit once more. There is no need to sign in again.',
  'failure.retry': 'Retry',
  'failure.copyCode': 'Copy',
  'failure.copied': 'Copied',
  'failure.technicalDetails': 'Technical details',
  'failure.tag.config': 'Configuration',
  'failure.tag.session': 'Session',
  'failure.tag.mfa': 'MFA',
  'failure.tag.permission': 'Permission',
  'failure.tag.notFound': 'Not found',
  'failure.tag.conflict': 'Conflict',
  'failure.tag.partial': 'Partial',
  'failure.tag.capacity': 'Capacity',
  'failure.tag.connection': 'Connection',
  'failure.tag.credential': 'Credential',
  'failure.tag.security': 'Security',
  'failure.tag.docker': 'Docker',
  'failure.tag.build': 'Build',
  'failure.tag.pipeline': 'Pipeline',
  'failure.tag.input': 'Request',
  'failure.tag.machine': 'Machine',
  'failure.tag.system': 'System',
  'failure.hint.signIn': 'Sign in again; if you just changed your password, use the new one.',
  'failure.hint.csrf': 'Submit once more; you do not need to sign in again.',
  'failure.tag.tenantSuspended': 'Tenant suspended',
  'failure.hint.tenantSuspended':
    'This tenant has been suspended: switch to another active tenant, or sign out and contact the platform administrator of this deployment.',
  'failure.hint.passwordChange': 'Change the password before using anything else.',
  'failure.hint.wrongPassword':
    'Enter the current password again; repeated failures trigger sign-in throttling.',
  'failure.hint.mfaSetup':
    'Follow the prompt to enroll an authenticator, then enter its six-digit code.',
  'failure.hint.mfaCode':
    'Wait for the authenticator to refresh, then enter the new six-digit code; repeated failures require a wait.',
  'failure.hint.mfaKey':
    'Ask a platform administrator to configure LIGHTNINGPOM_MFA_KEY, then retry.',
  'failure.hint.mfaEnrollmentState':
    'Reset the existing authenticator, or start enrollment again and confirm the new key.',
  'failure.hint.sso': 'Check the OIDC/SSO configuration, or sign in with a local account.',
  'failure.hint.permission':
    'Check the current tenant and role permissions, or ask an administrator for access.',
  'failure.hint.notFound':
    'Refresh the list and confirm the object still exists in the current tenant.',
  'failure.hint.conflict': 'Reload the latest state before acting; do not submit twice.',
  'failure.hint.partial': 'Review the details and retry only the parts that failed.',
  'failure.hint.capacity': 'Wait for existing sessions or tasks to finish, then retry.',
  'failure.hint.pipelineQueue':
    'Wait for in-flight runs to finish, or raise the concurrency and queue limits.',
  'failure.hint.agentOffline':
    'Confirm the machine is online and its agent session has not dropped, then retry.',
  'failure.hint.assetNetwork':
    'Check the asset address, port and network reachability, then retry.',
  'failure.hint.sshCredential': 'Update the SSH credential for this asset, then retry.',
  'failure.hint.hostKeyChanged':
    'Confirm this is an expected key rotation; otherwise stop and investigate a possible man-in-the-middle.',
  'failure.hint.hostKeyUnpinned': 'Probe the asset once, verify the fingerprint, then pin it.',
  'failure.hint.dockerUnsupported':
    'Confirm Docker is installed and running on this machine, or use a machine that supports Docker.',
  'failure.hint.docker':
    'Check the Docker service, resources and Swarm state on this machine, then retry.',
  'failure.hint.buildRunner':
    'Start a runner that advertises build capacity, or name an online runner in the configuration.',
  'failure.hint.buildConfigInUse':
    'Keep this configuration; resolve its build history first, because it cannot be deleted directly.',
  'failure.hint.buildReleaseState':
    'Check the build/release state and logs, wait for the current task to finish, then retry.',
  'failure.hint.buildRollback':
    'Check the rollback targets, confirmation echo and backup retention, then retry.',
  'failure.hint.artifactExpired':
    'Rebuild to produce a new artifact; downloads for the old artifact are closed.',
  'failure.hint.logCursor': 'Reopen the log window and read from the new cursor.',
  'failure.hint.pipelineDisabled':
    'Enable the pipeline, chain or declarative orchestration first, then retry.',
  'failure.hint.pipelineDefinition':
    'Open the pipeline editor and check the marked stages, conditions and upstream references.',
  'failure.hint.pipelineGrant':
    'Ask the grantor to approve the cross-tenant trigger again and confirm the grant has not expired.',
  'failure.hint.pipelineState':
    'Wait until the run reaches an actionable state, or start a new run.',
  'failure.hint.input':
    'Refresh the page and retry; if it persists, give the error code to an administrator.',
  'failure.hint.upload': 'Compress or split the file, then upload it again.',
  'failure.hint.nameTaken': 'Choose a different name or identifier and submit again.',
  'failure.hint.invitation':
    'Ask an administrator to send a new invitation; the old link may have expired.',
  'failure.hint.scriptTrigger':
    'Check the script trigger parameters and run conditions, then retry.',
  'failure.hint.notDispatchable':
    'This machine is a build runner and cannot run ordinary commands; use a dispatchable machine.',
  'failure.hint.internal':
    'Retry once; if it still fails, give the error code and time to an administrator.',
  'failure.hint.systemBackupUnsupported':
    'This deployment does not support that backup operation; use a supported method.',
  'failure.scope.account': 'Scope: the current account or tenant.',
  'failure.scope.machine': 'Scope: the current machine and its sessions.',
  'failure.scope.asset': 'Scope: the current asset connection.',
  'failure.scope.build': 'Scope: the current build and release operations.',
  'failure.scope.pipeline': 'Scope: the current pipeline and its runs.',
  'failure.scope.request': 'Scope: this request.',
  'failure.scope.system': 'Scope: the system features of this deployment.',
  'failure.hint.systemBackupUnavailable':
    'This deployment has no usable backup storage, so the backup list cannot be read. Ask a platform administrator to check the backup configuration, then retry.',
  'failure.scope.systemBackupUnavailable':
    'Scope: backups; certificates and settings remain available.',
  'failure.hint.systemCertificateUnavailable':
    'The deployment has no certificate encryption key, so the certificate list cannot be read. Ask a platform administrator to set lightningpom.system.certificate-key (environment variable LIGHTNINGPOM_SYSTEM_CERTIFICATE_KEY), then retry.',
  'failure.scope.systemCertificateUnavailable':
    'Scope: certificates; backups and settings remain available.',
  'failure.code.notSignedIn': 'This session is no longer signed in; sign in again',
  'failure.code.passwordChange':
    'This account still owes a password change: change it before using anything else',
  'failure.code.mfaRequired':
    'This account has a second factor: enter the six-digit code from its authenticator',
  'failure.code.mfaInvalid': 'That code is incorrect',
  'failure.code.mfaReplayed': 'That code has already been used; wait for the next one',
  'failure.code.mfaEnrollment':
    'This role requires a second factor: enroll an authenticator and confirm one code first',
  'failure.code.mfaUnavailable':
    'This deployment has no usable MFA key, so the second factor cannot complete',
  'failure.code.mfaAlreadyEnrolled':
    'This account already has an authenticator; reset it before enrolling another',
  'failure.code.mfaEnrollmentSuperseded':
    'This enrollment was replaced by another one; begin again and confirm the new secret',
  'failure.code.mfaNotEnrolled': 'This account has no authenticator registration',
  'failure.code.mfaVerifyRequired':
    'This sign-in still owes its second factor; enter the six-digit code to continue',
  'failure.code.mfaNotPending': 'This session has no second factor waiting to be verified',
  'failure.code.mfaThrottled': 'Too many wrong codes; wait before trying again',
  'failure.code.oidcUnavailable':
    'The external sign-in service is not usable right now; try later or use the password form above',
  'failure.code.ssoUnavailable':
    'The external sign-in provider (IdP) is not usable right now; try again later. Local password sign-in is unaffected.',
  'failure.code.wrongPassword': 'The current password did not match, so nothing was changed',
  'failure.code.dockerNotSupported':
    "This machine's agent has no Docker capability, so no request was sent",
  'failure.code.dockerFailed': 'The Docker engine on this machine did not answer',
  'failure.code.dockerTimeout': 'This machine did not answer the Docker request within ten seconds',
  'failure.code.dockerSessionGone':
    'The session with this machine ended; the waiting Docker request has no result',
  'failure.code.swarmUnavailable':
    "This machine's Docker engine is not a Swarm manager, so it cannot answer for the cluster",
  'failure.code.swarmRejected': "This machine's Docker engine refused the Swarm question",
  'failure.code.serviceRejected':
    'This machine refused the service request: the definition version or state it holds did not match',
  'failure.code.scriptTriggerRejected':
    'That trigger token is not accepted: unknown, revoked or expired',
  'failure.code.scriptTriggerForbidden':
    'The operator who created this trigger may no longer dispatch, so the door is closed',
  'failure.code.scriptTriggerThrottled':
    'This trigger is still inside its minimum interval; retry shortly',
  'failure.code.fileManagerBusy':
    'The file manager is running another archive operation; try again shortly',
  'failure.code.internalError':
    'The control plane failed this request; the server log has the reason',
  'failure.code.uploadTooLarge':
    'That file is larger than this deployment can carry; send a smaller one or raise the ceiling on this deployment',
  'failure.code.nameTaken': 'That name is already taken (a machine, a script or an account)',
  'failure.code.roleEscalation':
    'This role would grant a member access beyond this tenant and cannot be saved',
  'failure.code.roleSlugTaken': 'That role slug is already taken; choose another and retry',
  'failure.code.roleBuiltinImmutable':
    'Built-in roles cannot be changed; copy the role and edit the copy instead',
  'failure.code.roleVersionConflict':
    'This role was changed by someone else; reload the latest state and try again',
  'failure.code.lastFullRole':
    'This is the last full-privilege role and cannot be deleted or downgraded',
  'failure.code.platformAdminAlreadyExists':
    'That account is already a platform administrator; no second grant is needed',
  'failure.code.lastPlatformAdmin':
    'This is the last platform administrator and cannot be removed; grant another account first',
  'failure.code.tenantExists': 'That tenant identifier is already taken; choose another',
  'failure.code.invalidRequest':
    'This platform cannot serve that request: check the fields and the values first',
  'failure.code.invitationInvalid':
    'This invitation can no longer be used (expired, already used or revoked); ask the sender for a new one',
  'failure.code.wrongMethod': 'This route does not take that request method',
  'failure.code.wrongContentType': 'This route does not read that content type',
  'failure.code.missingParameter': 'The request did not carry one of its parameters',
  'failure.code.missingPart': 'The upload carried no file part',
  'failure.code.malformedParameter': 'A parameter is not in the form this route expects',
  'failure.code.unreadableBody': 'The request body did not read as JSON; check what was sent',
  'failure.code.unknownPath': 'No API route exists at that path; check the spelling or the version',
  'failure.code.assetUnreachable': 'The asset could not be reached at that address and port',
  'failure.code.sshAuthFailed': 'The asset refused the stored credential',
  'failure.code.hostKeyChanged':
    'The host key differs from the pinned one; refused before any credential was offered',
  'failure.code.notFound': 'No such object, or it is not in the current tenant',
  'failure.code.hostKeyUnpinned': 'This asset has no pinned host key yet; probe it once first',
  'failure.code.terminalLimit':
    'This account has used every terminal slot on this instance; close one first',
  'failure.code.execLimit': 'The exec capacity is full (rate limited); retry shortly',
  'failure.code.notDispatchable': 'This is not a dispatchable machine (it is a build runner)',
  'failure.code.terminalTicketExpired':
    'The terminal ticket is invalid or expired; open the terminal again',
  'failure.code.tenantSuspended': 'The tenant is suspended.',
  'failure.code.conflict': 'This object changed after you read it; reload and try again',
  'failure.code.mcpServerNotFound':
    'This external MCP server does not exist, or it belongs to another tenant',
  'failure.code.modelToolsUnsupported':
    'This model is not marked for tool calling, so it cannot run MCP tool chats',
  'failure.code.mcpCacheLimit':
    'Every cached MCP connection of this tenant is busy; finish a running session and retry',
  'failure.code.toolSchemaUnsupported':
    "This tool's input schema uses constructs the console cannot project, so it cannot be approved",
  'failure.code.partialOperation':
    'The extraction or compression only partly completed; files already written to the host cannot be rolled back automatically, so check the target directory first.',
  'failure.code.artifactExpired': 'This build artifact expired; its index and downloads are closed',
  'failure.code.logCursorInvalid': 'That log cursor is invalid; reopen the log window',
  'failure.code.pipelineConflict':
    'This pipeline already has an active run; wait for it or cancel it first',
  'failure.code.pipelineDisabled': 'This pipeline is disabled; enable it before triggering a run',
  'failure.code.pipelineGraphInvalid':
    'The pipeline stage graph is invalid; check dependencies, joins and stage settings',
  'failure.code.pipelineConditionInvalid':
    'The pipeline condition is invalid; check its syntax and references',
  'failure.code.pipelineFormatUnsupported':
    'That pipeline format version is unsupported and cannot be downgraded',
  'failure.code.pipelineDagDisabled': 'Declarative pipeline orchestration is not enabled',
  'failure.code.pipelineQueueFull':
    'The pipeline admission queue is full; wait or ask a platform administrator to resolve it',
  'failure.code.pipelineLimitExceeded':
    'The pipeline exceeds its stage, dependency or instance limit',
  'failure.code.pipelineStageNotRetryable':
    'This stage is not terminal, still has active descendants, or cannot be retried',
  'failure.code.pipelineChainConflict': 'A chain already exists for this pipeline pair and status',
  'failure.code.pipelineChainCycle': 'The chain configuration contains a cycle and cannot be saved',
  'failure.code.pipelineChainInvalid':
    'The chain parameters, expression or target revision are invalid',
  'failure.code.pipelineChainLimit': 'The chain exceeds its fan-out, fan-in or queue limit',
  'failure.code.pipelineChainDisabled': 'Pipeline chains are not enabled',
  'failure.code.pipelineGrantInvalid':
    'The cross-tenant grant shape, references, expiry or counterparty tenant is invalid',
  'failure.code.pipelineGrantRequired': 'No approved cross-tenant grant covers this trigger',
  'failure.code.pipelineGrantExpired': 'The cross-tenant grant covering this trigger has expired',
  'failure.code.pipelineTemplateBindingInvalid':
    'A shared template placeholder is unbound, or its resource does not belong to this tenant',
  'failure.code.approvalDenied': 'You are not allowed to decide this pipeline approval',
  'failure.code.approvalNotPending': 'This approval is no longer waiting for a decision',
  'failure.code.runNotCancellable': 'This run cannot be cancelled in its current state',
  'failure.code.stageRefInvalid':
    'A stage reference is invalid; check its upstream stage and release targets',

  'result.title': 'This result',
  'result.status': 'Status',
  'result.exitCode': 'Exit code',
  'result.exitNull': 'none (aborted, or the result never came back)',
  'result.flags': 'Flags',
  'result.truncated': 'Output truncated',
  'result.outputIncomplete': 'Output end never arrived',
  'result.timedOut': 'Timed out',
  'result.environmentDropped': 'Environment dropped',
  'result.refused': 'Refused: {code}',
  'result.complete': 'Complete',
  'result.explainer':
    'Only the status, digest and byte count are here, not the output itself. Poll until the run is terminal.',

  'nav.org': 'Tenants & members',
  'nav.builds': 'Build jobs',
  'nav.pipelines': 'Pipelines',
  'nav.home': 'Home',
  'nav.registries': 'Registries',
  'chart.dataTable': 'Chart data',
  'chart.idle': 'No activity in this window',
  'chart.empty': 'No data',
  'chart.other': 'Other',
  'permission.denied': 'Your roles do not grant this page.',
  'permission.loading': 'Loading your permissions…',
  'permission.unavailable':
    'Your permissions could not be read. The console is closed until they are.',

  'failure.code.buildConfigInUse':
    'This configuration still has build history; the history is evidence and is not cascaded away.',
  'failure.code.buildRunnerNoRunner':
    'No build runner is online. Start one, or name one that is connected.',
  'failure.code.buildRunnerAmbiguous':
    'Several build runners are online; name one - the platform does not guess where work runs.',
  'failure.code.buildRunnerUnknown': 'The named runner is not on this tenant runner roster.',
  'failure.code.buildRunnerOffline': 'The named runner is not connected.',
  'failure.code.buildReleaseNotSucceeded':
    'Only a succeeded build has artifacts to release; this run did not succeed.',
  'failure.code.buildReleaseAlreadyRunning':
    'This run already has a release running; wait for it or read its status.',
  'failure.code.buildReleaseAlreadyFinished':
    'This release already finished; a cancel cannot change what landed.',
  'failure.code.buildReleaseNotFound': 'This release does not exist in the current tenant.',
  'failure.code.buildReleaseStillRunning':
    'This release is still running; wait for its terminal before undoing it.',
  'failure.code.buildRollbackUnknownTarget':
    'A target in the request is not part of this release; reselect and retry.',
  'failure.code.buildRollbackConfirmMismatch':
    'The echo does not match the selected targets; fill in their ids joined by commas.',
  'failure.code.buildRollbackAlreadyRunning':
    'A rollback of this release is already running; wait for it to finish.',
  'failure.code.buildRollbackBackupExpired':
    'Some kept content is past its retention window; the whole rollback was refused and the missing files are named.',
  'failure.code.buildRollbackNothingToDo': 'This release has no file left to roll back.',
  'failure.code.systemBackupUnavailable': 'The backup service is unavailable',
  'failure.code.systemBackupUnsupported': 'This deployment does not support that backup operation',
  'failure.code.systemCertificateUnavailable': 'Certificate storage is unavailable',
  'failure.nonJson': 'The control plane answered with a body that is not JSON.',
  'failure.timeoutDetail': 'The control plane did not answer within {timeout} ms.',
  'failure.terminalFailed': 'The terminal session failed.',
  'result.stdout': 'stdout',
  'result.stderr': 'stderr',
  'common.id': 'ID',
  'app.language': 'Language',
  'app.theme': 'Theme',
  'app.textSize': 'Text size',
  'app.preferences': 'Preferences',
  'app.textSize.100': '100%',
  'app.textSize.125': '125%',
  'app.textSize.150': '150%',
  'app.textSize.200': '200%',
  'common.table.density': 'Density',
  'common.table.density.small': 'Compact',
  'common.table.density.medium': 'Comfortable',
  'common.table.density.large': 'Spacious',
  'common.table.columns': 'Columns',
  'common.table.display': 'Display',
  'common.table.columns.reset': 'Reset columns',
  'common.table.columns.keepOne': 'Keep at least one column',
  'common.table.view': 'View',
  'common.table.view.table': 'Table',
  'common.table.view.cards': 'Cards',
  'common.table.moveUp': 'Move up',
  'common.table.moveDown': 'Move down',
  'common.table.group': 'Group {n}',
  'common.copied': 'Copied',

  // The enum vocabulary: the only source EnumTag / enumLabel reads. Keys are `domain.BACKEND_VALUE`;
  // values are what the operator reads. A new backend value must land here or EnumTag falls back to
  // showing the raw key.
  'enum.scriptKind.SHELL': 'Shell script',
  'enum.scriptKind.ARGV': 'ARGV',
  'enum.transferState.IN_FLIGHT': 'In flight',
  'enum.transferState.COMPLETED': 'Completed',
  'enum.transferState.FAILED': 'Failed',
  'enum.transferState.CANCELLED': 'Cancelled',
  'enum.swarmNodeState.UNKNOWN': 'Unknown',
  'enum.swarmNodeState.DOWN': 'Down',
  'enum.swarmNodeState.READY': 'Ready',
  'enum.swarmNodeState.DISCONNECTED': 'Disconnected',
  'enum.swarmRole.MANAGER': 'Manager',
  'enum.swarmRole.WORKER': 'Worker',
  'enum.swarmTaskState.NEW': 'New',
  'enum.swarmTaskState.ALLOCATED': 'Allocated',
  'enum.swarmTaskState.PENDING': 'Pending',
  'enum.swarmTaskState.ASSIGNED': 'Assigned',
  'enum.swarmTaskState.ACCEPTED': 'Accepted',
  'enum.swarmTaskState.PREPARING': 'Preparing',
  'enum.swarmTaskState.READY': 'Ready',
  'enum.swarmTaskState.STARTING': 'Starting',
  'enum.swarmTaskState.RUNNING': 'Running',
  'enum.swarmTaskState.COMPLETE': 'Complete',
  'enum.swarmTaskState.SHUTDOWN': 'Shutdown',
  'enum.swarmTaskState.FAILED': 'Failed',
  'enum.swarmTaskState.REJECTED': 'Rejected',
  'enum.swarmTaskState.REMOVE': 'Remove',
  'enum.swarmTaskState.ORPHANED': 'Orphaned',
  'enum.networkScope.local': 'Local',
  'enum.networkScope.global': 'Global',
  'enum.networkScope.swarm': 'Swarm',
  'enum.batchStatus.RUNNING': 'Running',
  'enum.batchStatus.SUCCEEDED': 'Succeeded',
  'enum.batchStatus.FAILED': 'Failed',
  'enum.batchStatus.PARTIAL': 'Partial',
  'enum.batchStatus.CANCELLED': 'Cancelled',
  'enum.batchTargetState.QUEUED': 'Queued',
  'enum.batchTargetState.RUNNING': 'Running',
  'enum.batchTargetState.SUCCEEDED': 'Succeeded',
  'enum.batchTargetState.FAILED': 'Failed',
  'enum.batchTargetState.ABORTED': 'Aborted',
  'enum.batchTargetState.TIMED_OUT': 'Timed out',
  'enum.batchTargetState.CANCELLED': 'Cancelled',
  'enum.releaseStatus.RUNNING': 'Releasing',
  'enum.releaseStatus.SUCCEEDED': 'Released',
  'enum.releaseStatus.PARTIAL': 'Partial',
  'enum.releaseStatus.FAILED': 'Failed',
  'enum.releaseStatus.CANCELLED': 'Cancelled',
  'enum.alertRuleType.AGENT_STALE': 'Agent heartbeat expired',
  'enum.alertRuleType.TRANSFER_STALLED': 'Transfer stalled',
  'enum.alertRuleType.TRANSFER_FAILED': 'Transfer failed',
  'enum.alertRuleType.BUILD_FAILED': 'Build failed',
  'enum.alertRuleType.RELEASE_FAILED_OR_PARTIAL': 'Release failed or partial',
  'enum.alertRuleType.AGENT_RESOURCE': 'Agent resource pressure',
  'enum.alertRuleType.SERVICE_FAILED': 'Service failed',
  'enum.alertRuleType.SERVICE_UNHEALTHY': 'Service unhealthy',
  'enum.alertChannelKind.EMAIL': 'Email',
  'enum.alertChannelKind.WEBHOOK': 'Webhook',
  'enum.mcpRole.OWNER': 'Owner',
  'enum.mcpRole.OPERATOR': 'Operator',
  'enum.mcpRole.OBSERVER': 'Observer',
  'enum.admissionScope.TENANT': 'Tenant',
  'enum.admissionScope.DEFINITION': 'Pipeline definition',
  'enum.admissionScope.GLOBAL': 'Global',
  'enum.artifactKind.file': 'File',
  'enum.artifactKind.dir': 'Directory',
};
