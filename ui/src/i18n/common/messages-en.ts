// ui/src 的文案（English）。命名空间：app, chart, common, failure, nav, permission, reconnect, result, shell。
// 键必须与同目录的 messages-zh.ts 一一对应，改这里请同步另一份。

export const commonEn = {
  'nav.alerts': 'Alerts',
  'app.title': 'LightningPom Console',
  'app.subtitle': 'Operator interface',
  'app.loadingScreen': 'Loading this screen…',
  'app.checkingSession': 'Confirming the current session…',
  'app.theme.light': 'Light',
  'app.theme.dark': 'Dark',
  'app.openMenu': 'Open the navigation menu',
  'nav.system': 'System',
  'nav.label': 'Primary navigation',
  'nav.drawerTitle': 'Navigation menu',
  'nav.resize': 'Resize navigation',
  'nav.agents': 'Machines',
  'nav.assets': 'Assets',
  'nav.scripts': 'Scripts',
  'nav.audit': 'Audit & operations',
  'nav.me': 'My account',

  'shell.mountMissing': 'The operator interface mount point lightningpom-shell was not found',
  'shell.code.home': 'OVERVIEW',
  'shell.code.audit': 'AUDIT',
  'shell.code.registries': 'REGISTRIES',
  'shell.code.org': 'ORG',

  'common.refresh': 'Refresh',
  'common.actions': 'Actions',
  'common.save': 'Save',
  'common.edit': 'Edit',
  'common.delete': 'Delete',
  'common.undo': 'Undo',
  'common.redo': 'Redo',
  'common.readAt': 'Read at {at}',
  'common.readStale': 'May be stale: read at {at}',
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
  'common.cancel': 'Cancel',
  'common.close': 'Close',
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
  'failure.throttled': 'Too many sign-in attempts; try again later',
  'failure.noAgentSession': 'That machine has no active session right now',
  'failure.status': 'The control plane answered {status}',
  'failure.csrfDetail':
    'The CSRF token in this session does not pair with the control plane; submit once more. There is no need to sign in again.',
  'failure.code.notSignedIn': 'This session is no longer signed in; sign in again',
  'failure.code.passwordChange':
    'This account still owes a password change: change it before using anything else',
  'failure.code.mfaRequired':
    'This account has a second factor: enter the six-digit code from its authenticator',
  'failure.code.mfaInvalid': 'That code is not correct',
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
  'failure.code.conflict': 'This object changed after you read it; reload and try again',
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
  'result.complete': 'Complete',
  'result.explainer':
    'Only the status, digest and byte count are here, not the output itself. Poll until the run is terminal.',

  'nav.org': 'Tenants & members',
  'nav.builds': 'Builds',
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
  'failure.nonJson': 'The control plane answered with a body that is not JSON.',
  'failure.timeoutDetail': 'The control plane did not answer within {timeout} ms.',
  'failure.terminalFailed': 'The terminal session failed.',
  'result.stdout': 'stdout',
  'result.stderr': 'stderr',
  'common.id': 'ID',
  'app.language': 'Language',
  'app.theme': 'Theme',
  'common.table.density': 'Density',
  'common.table.density.small': 'Compact',
  'common.table.density.medium': 'Comfortable',
  'common.table.density.large': 'Spacious',
  'common.table.columns': 'Columns',
  'common.table.columns.reset': 'Reset columns',
  'common.table.view': 'View',
  'common.table.view.table': 'Table',
  'common.table.view.cards': 'Cards',
  'common.table.moveUp': 'Move up',
  'common.table.moveDown': 'Move down',
};
