// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

// screens/organization 的文案（English）。命名空间：org, variables。
// 键必须与同目录的 messages-zh.ts 一一对应，改这里请同步另一份。

export const organizationEn = {
  'org.tabs.members': 'Members & accounts',
  'org.tabs.access': 'Invitations & sessions',
  'org.tabs.roles': 'Roles & permissions',
  'org.tabs.settings': 'Tenant settings',
  'org.roles.title': 'Roles & permissions',
  'org.roles.explainer':
    'A role decides which menus a member sees and which actions they can take. Built-in roles are read-only; custom roles can be created, edited and deleted. Changing a role signs its members out.',
  'org.roles.new': 'New role',
  'org.roles.kind': 'Kind',
  'org.roles.builtin': 'Built-in',
  'org.roles.custom': 'Custom',
  'org.roles.menus': 'Menus',
  'org.roles.actions': 'Actions',
  'org.roles.scopes': 'Data scopes',
  'org.roles.edit': 'Edit',
  'org.roles.delete': 'Delete',
  'org.roles.deleteTitle': 'Delete role {slug}?',
  'org.roles.deleteBody':
    'Members holding this role will be signed out. Built-in roles cannot be deleted.',
  'org.roles.deleteOk': 'Delete role',
  'org.roles.unread': 'The roles could not be read',
  'org.roles.empty': 'This tenant has no custom roles yet - create one with “New role” above',
  'org.roles.count': '{count} items',
  'org.roles.slug': 'Slug',
  'org.roles.editor.createTitle': 'New role',
  'org.roles.editor.editTitle': 'Edit role · {slug}',
  'org.roles.editor.slug': 'Slug',
  'org.roles.editor.slugHint':
    '1-64 lower-case letters, digits or hyphens; immutable after creation.',
  'org.roles.editor.slugInvalid': 'A slug may contain only lower-case letters, digits and hyphens',
  'org.roles.editor.needSlug': 'Enter a slug',
  'org.roles.editor.menus': 'Menu permissions',
  'org.roles.editor.menusHint': 'Selecting a button adds the action it requires.',
  'org.roles.editor.menuPages': 'Pages',
  'org.roles.editor.menuButtons': 'Buttons',
  'org.roles.editor.actions': 'Action permissions',
  'org.roles.editor.scopes': 'Data scopes',
  'org.roles.editor.scopesHint':
    'Scopes follow the chosen template; editing menus and actions does not change them.',
  'org.roles.editor.template': 'Scope template',
  'org.roles.editor.templateHint': 'The new role clones this role’s data scopes.',
  'org.roles.editor.needTemplate': 'Choose a scope template',
  'org.roles.editor.save': 'Save role',
  'org.roles.editor.saved': 'Role saved',
  'org.tenant.title': 'Tenants',
  'org.tenant.currentName': 'Current tenant: {name}',
  'org.tenant.explainer':
    'This lists only the tenants this account can stand in, not a fleet-wide directory. Switching changes the session id and re-reads roles for that tenant; founding a tenant does not move the current session.',
  'org.tenant.id': 'Tenant identifier',
  'org.tenant.unnamed': 'Unnamed (bootstrap tenant)',
  'org.roles': 'Roles',
  'org.roles.need': 'Choose at least one role',
  'org.tenant.current': 'Current',
  'org.tenant.suspended': 'Suspended',
  'org.tenant.switch': 'Switch',
  'org.tenant.switchOk': 'Confirm switch',
  'org.tenant.switchConfirmTitle': 'Switch tenant?',
  'org.tenant.switchConfirmBody':
    "The session id changes and roles are re-read for the new tenant; the other screens read again rather than keeping the old tenant's data.",
  'org.tenant.createTitle': 'New tenant',
  'org.tenant.displayName': 'for example Delivery team one',
  'org.tenant.needDisplayName': 'Enter a display name',
  'org.tenant.create': 'Create',
  'org.tenant.selfServeBlocked':
    'Self-service tenant creation is off or the deployment has reached its tenant ceiling; contact a platform administrator to open one.',
  'org.tenant.created': 'Tenant {tenant} created',
  'org.tenant.createdBody':
    'The session stayed in the original tenant; use the tenant switcher in the rail to move.',
  'org.tenant.noTenants': 'This account has no other tenants',
  'org.tenant.unread': 'The tenant list could not be read',

  'org.noMembers': 'This tenant has no members yet',
  'org.members.unread': 'The roster could not be read',
  'org.members.title': 'Members',
  'org.members.ownerOnly':
    'Member and account management is granted to OWNER only. Other roles still see this screen and get the 403 with its machine code - the console does not hide the permission for the control plane.',
  'org.members.loginName': 'Login name',
  'org.members.displayName': 'Display name',
  'org.members.id': 'Member',
  'org.members.idFromRoster': 'Select a member or former member',
  'org.members.needUserId': 'Select a member',
  'org.members.grantBy': 'Identify the account by',
  'org.members.byId': 'By member',
  'org.members.byLoginName': 'Login name',
  'org.members.needLoginName': 'Enter a login name',
  'org.members.loginNameHint':
    'Use this for an existing account this tenant has never seen: the platform resolves the login name, and the answer never names that tenant.',
  'org.members.active': 'Active',
  'org.members.disabled': 'Suspended',
  'org.members.grantTitle': 'Grant roles',
  'org.members.grant': 'Grant',
  'org.members.granted': 'Roles granted',
  'org.members.roles': 'Roles',
  'org.members.rolesTitle': 'Roles for {name}',
  'org.members.rolesExplainer':
    'Choose the tenant roles this member holds. Custom roles appear by slug; the set is replaced as one write.',
  'org.members.rolesPlaceholder': 'Choose roles',
  'org.members.rolesSaved': 'Member roles replaced',
  'org.members.revoke': 'Revoke roles',
  'org.members.revokeOk': 'Revoke',
  'org.members.revokeConfirmTitle': "Revoke all of this person's roles in this tenant?",
  'org.members.revokeConfirmBody':
    'The revocation is written to the audit chain. If this is the last OWNER, the control plane refuses with 400, not 403.',
  'org.members.revoked': 'Roles revoked',
  'org.members.disable': 'Suspend',
  'org.members.enable': 'Reinstate',
  'org.members.disableConfirmTitle': 'Change whether this account can sign in?',
  'org.members.disableConfirmBody':
    "The change takes effect from the next request. Suspending ends this account's sessions in every tenant - already-open connections are not closed - and suspending the last usable OWNER is refused with 400. Reinstating restores sign-in immediately.",
  'org.members.statusChanged': 'Account status changed',
  'org.members.resetPassword': 'Reset password',
  'org.members.resetTitle': 'Give {name} a new password',
  'org.members.resetBody':
    'The new secret appears only in this request; the store keeps a digest. This account must replace it with its own on the next sign-in.',
  'org.members.resetSubmit': 'Reset',
  'org.members.resetDone': 'Password reset',
  'org.members.oidcUnbind': 'Unbind enterprise identity',
  'org.members.oidcUnbindTitle': "Unbind {name}'s enterprise identity",
  'org.members.oidcUnbindBody':
    "The emergency repair for a departure, a recycled email or an impersonated binding: removes the account's binding under this issuer and ends every session it holds in every tenant; the local password stays. Audited as identity.oidc.unbind.",
  'org.members.oidcIssuer': 'Issuer URL',
  'org.members.oidcIssuerHint':
    "The deployment's configured OIDC issuer (e.g. https://sso.example.com/realms/acme); the audit chain's identity.oidc.bind detail.issuer names it. An account with no binding under this issuer answers 400.",
  'org.members.oidcNeedIssuer': 'The issuer URL is required',
  'org.members.oidcUnbindOk': 'Unbind',
  'org.members.oidcUnbindDone':
    'The enterprise identity is unbound and every session of the account has ended.',
  'org.members.formerTitle': 'Former members',
  'org.members.formerExplainer':
    "Rebuilt from this tenant's audit chain, not from the account table; the id can be pasted into the grant form above.",
  'org.members.formerEmpty': 'This tenant has not removed anybody yet',
  'org.members.formerUnread': 'The former-members list could not be read',
  'org.members.formerRemovedAt': 'Removed at',
  'org.members.formerFill': 'Fill grant form',
  'org.members.formerIncomplete':
    'This read walked {read} chain rows, so older removals may not be in the table.',

  'org.sessions.title': 'Online sessions',
  'org.sessions.explainer':
    'Sessions with activity in this tenant during the last 30 minutes. Reading and evicting are granted to OWNER only; eviction takes effect on the next request - when the session is your own, this console returns to the sign-in screen after its next request. Connections already open are not closed.',
  'org.sessions.createdAt': 'Signed in at',
  'org.sessions.lastSeenAt': 'Last activity',
  'org.sessions.empty': 'No session has been active in this tenant during the last 30 minutes',
  'org.sessions.unread': 'The online sessions could not be read',
  'org.sessions.evict': 'Evict',
  'org.sessions.evictOk': 'Confirm eviction',
  'org.sessions.evictConfirmTitle': 'End this session?',
  'org.sessions.evictConfirmBody':
    "The next request carrying this session is refused; connections it already opened are not closed. When it is your own session, this console's next request is refused too.",
  'org.sessions.evicted': 'Session evicted',

  'org.invitations.title': 'Pending invitations',
  'org.invitations.explainer':
    'Accepting an invitation creates a new account: the login name and roles are fixed here, and the invited person chooses the password at acceptance. The secret appears in the creation response only and is stored as a digest; an expired or revoked invitation leaves no account behind.',
  'org.invitations.loginName': 'Login name',
  'org.invitations.displayName': 'Display name',
  'org.invitations.roles': 'Roles',
  'org.invitations.createdAt': 'Created at',
  'org.invitations.expiresAt': 'Expires at',
  'org.invitations.expired': 'Expired',
  'org.invitations.revoke': 'Revoke',
  'org.invitations.revokeConfirmTitle': 'Revoke this invitation?',
  'org.invitations.revokeConfirmBody':
    'The secret stops working immediately; an invitation that was already accepted is not affected.',
  'org.invitations.revoked': 'Invitation revoked',
  'org.invitations.create': 'Invite somebody',
  'org.invitations.createTitle': 'Create an invitation',
  'org.invitations.createExplainer':
    'The login name must not belong to an account yet; an existing account joins through the membership grant above.',
  'org.invitations.ttlHours': 'Valid for (hours)',
  'org.invitations.ttlHint': 'Between 1 and 168 hours; 72 by default.',
  'org.invitations.created': 'Invitation created',
  'org.invitations.secretTitle': 'Send this link to the invited person',
  'org.invitations.secretExplainer':
    'The secret is shown once and cannot be read again after this dialog closes; the link carries it.',
  'org.invitations.copy': 'Copy link',
  'org.invitations.copied': 'Link copied',
  'org.invitations.copyFailed':
    'The browser refused the clipboard; select the link below and copy it by hand.',
  'org.invitations.empty':
    'This tenant has no pending invitations - send one with “Invite somebody” above',
  'org.invitations.unread': 'The pending invitations could not be read',

  'org.password': 'Password',
  'org.password.need': 'Enter a password',
  'org.password.tooShort': 'A password is at least {min} characters',
  'org.password.confirm': 'Repeat the password',
  'org.password.mismatch': 'The two passwords do not match',
  'org.accounts.title': 'Accounts',
  'org.accounts.explainer':
    'Creating an account also grants the chosen roles in the current tenant. The operator supplies the first password; that person must change it on first sign-in. No password is echoed back.',
  'org.accounts.loginName': 'Login name',
  'org.accounts.needLoginName': 'Enter a login name',
  'org.accounts.needDisplayName': 'Enter a display name',
  'org.accounts.password': 'Initial password',
  'org.accounts.create': 'Create account',
  'org.accounts.created': '{name} created',
  'org.accounts.createdBody':
    'id {id}, roles {roles}; the roster above will show them on its next read.',
  'org.accounts.createdPassword': 'Initial password (shown only here; it cannot be read again):',

  'variables.title': 'Tenant environment variables',
  'variables.explainer':
    "These values are injected into this tenant's script runs and build commands. The list shows names only: a sealed value is opened on the control plane at render time, and a plaintext one is not read back either.",
  'variables.precedence':
    'Precedence: run parameters beat tenant variables. When a name exists in both, the run wins; ${name} inside a build command expands from this set too.',
  'variables.key': 'Name',
  'variables.value': 'Value',
  'variables.secret': 'Store as a secret',
  'variables.plain': 'Plaintext',
  'variables.sealed': 'Secret',
  'variables.secretHint':
    'Checked values are stored in the envelope and never read back by the list or any read route; plaintext values are withheld too, so overwrite one to change it.',
  'variables.updatedAt': 'Updated at',
  'variables.updatedBy': 'Updated by',
  'variables.save': 'Save',
  'variables.saved': 'Variable {key} is saved',
  'variables.deleted': 'Variable {key} is deleted',
  'variables.deleteMissing': 'That variable was already gone',
  'variables.deleteConfirmTitle': 'Delete this variable?',
  'variables.deleteConfirmBody': 'After {key} is deleted, the next run no longer receives it.',
  'variables.deleteSealedNote':
    'This is a sealed variable: its value is never shown, and there is no copy to look up after deletion.',
  'variables.deleteOk': 'Delete variable',
  'variables.needKey': 'Give the variable a name',
  'variables.needValue': 'Give the variable a value',
  'variables.keyHint':
    'A name is letters, digits and underscores, starting with a letter or underscore',
  'variables.empty':
    'This tenant has no environment variables yet - add one to give scripts and stages their settings',
  'variables.unread': 'The variable list could not be read',
  'variables.aiLegacyTitle': 'Legacy AI_* variables detected',
  'variables.aiLegacyBody':
    'These variables remain as a fallback; AI model settings prefer the platform catalogue and this tenant’s keys.',
  'variables.aiLegacyAction': 'Open AI model settings',
};
