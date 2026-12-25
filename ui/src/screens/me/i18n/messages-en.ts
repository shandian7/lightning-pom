// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

// screens/me 的文案（English）。命名空间：acceptInvite, account, me, mfa, mfaVerify, rotate, signIn, who。
// 键必须与同目录的 messages-zh.ts 一一对应，改这里请同步另一份。

export const meEn = {
  'account.owingPasswordChange': 'Password change owed',

  signIn: 'Sign in',
  'signIn.tenant': 'Tenant',
  'signIn.tenantStandalone': 'Standalone',
  'signIn.loginName': 'Login name',
  'signIn.password': 'Password',
  'signIn.capsLock': 'Caps Lock is on; the password will be typed in capitals',
  'signIn.submit': 'Enter the console',
  'signIn.forgotHint': 'Forgot the password? Ask an administrator of this deployment to reset it.',
  'signIn.needLoginName': 'Enter a login name',
  'signIn.needPassword': 'Enter a password',
  'signIn.codeTitle': 'Enter the code',
  'signIn.codeExplainer':
    'This account has a second factor. Enter the six digits the authenticator is showing; the password is verified again on the same request.',
  'signIn.code': 'Six-digit code',
  'signIn.needCode': 'Enter the six-digit code',
  'signIn.submitCode': 'Verify and sign in',
  'signIn.back': 'Back',
  'signIn.oidcDivider': 'or',
  'signIn.oidc': 'Sign in with {name}',
  'signIn.oidcFailed':
    'The external sign-in did not complete. Try again, or use the password form above.',
  'signIn.optionsUnread':
    'The sign-in options (external sign-in / tenant list) could not be read; password sign-in still works, or retry the read.',
  'mfaVerify.title': 'Finish the second factor',
  'mfaVerify.explainer':
    'The external issuer proved who you are; this account still requires the six-digit code from your authenticator.',
  'mfaVerify.code': 'Six-digit code',
  'mfaVerify.needCode': 'Enter the six-digit code',
  'mfaVerify.submit': 'Verify and continue',
  'mfaVerify.invalid': 'The code is not correct; enter it again',
  'mfaVerify.replayed': 'That code has already been used; wait for the next one',
  'mfaVerify.signOut': 'Sign out',
  'rotate.title': 'The password must be changed first',
  'rotate.explainer':
    "Someone else set this account's password. Until it is changed, every endpoint answers 403 except signing in and this change itself.",
  'rotate.explainerRefused':
    'An administrator reset this password while you were using the console. Until you replace it, every route answers 403 except signing in and this change itself - the refusal you just read is saying exactly that.',
  'rotate.trailUnavailable':
    'That question has no answer right now - which is not the same as nobody having moved it.',
  'rotate.trailTruncated':
    'This read reached back {read} events from the end of the chain, so an earlier change may lie in the part not read.',
  'rotate.resetBy': '{name} reset this password on {at}.',
  'rotate.resetById':
    'Account {id} reset this password on {at}; this deployment has no name left for that account.',
  'rotate.firstPasswordBy': '{name} handed this account its first password on {at}.',
  'rotate.firstPasswordById':
    'Account {id} handed this account its first password on {at}; this deployment has no name left for that account.',
  'rotate.firstPasswordBootstrap':
    "This account was brought up by the deployment bootstrap; its first password came from the deployment's configuration.",
  'rotate.current': 'Current password',
  'rotate.next': 'New password',
  'rotate.needCurrent': 'Enter the current password',
  'rotate.needNext': 'Enter a new password',
  'rotate.submit': 'Change password',
  'who.title': 'Signed in',
  'who.signOut': 'Sign out',
  'who.operator': 'Operator',
  'who.tenant': 'Current tenant',
  'who.roles': 'Roles',
  'who.explainer':
    'Machines, commands and aborts, the audit chain and the operations summary are all in the left-hand column; every one of them goes through the same contract (see docs/API.md).',
  'me.trailTitle': 'What the chain records about this account',
  'me.trail.empty': 'No entry recorded for this account yet.',
  'me.trailAction': 'Action',
  'me.trailAt': 'When',
  'me.trailBy': 'By',
  'me.trailTruncated':
    'This read reached back {read} events from the end of the chain, so older events may lie in the part not read.',
  'me.trailUnavailable': 'This trail cannot be read right now.',

  'mfa.title': 'Second factor',
  'mfa.explainer':
    'The second factor is off by default. Only after you enroll and confirm an authenticator will sign-in ask for the six-digit code; one code is spent once.',
  'mfa.loading': 'Reading the second-factor status…',
  'mfa.unread': 'The second-factor status could not be read',
  'mfa.enrolled': 'Enabled',
  'mfa.notEnrolled': 'Not enabled',
  'mfa.required': 'Required by deployment policy',
  'mfa.optional': 'You may enable it',
  'mfa.enroll': 'Enable the second factor',
  'mfa.retry': 'Retry enrollment',
  'mfa.enrollExplainer':
    'Type the secret below into the authenticator, or copy the otpauth link. It takes effect only after one six-digit code is confirmed.',
  'mfa.secret': 'Secret',
  'mfa.uri': 'otpauth link',
  'mfa.code': 'Six-digit code',
  'mfa.codeHint': 'The number the authenticator is showing now',
  'mfa.needCode': 'Enter the six-digit code',
  'mfa.activate': 'Confirm and enable',
  'mfa.activated': 'Second factor enabled',
  'mfa.disable': 'Disable the second factor',
  'mfa.disableBody':
    'A current code is required. After this, the next sign-in of this account will not ask for a code.',
  'mfa.disabled': 'Second factor disabled',
  'mfa.requiredCannotDisable':
    "This account's roles require a second factor, so it cannot be disabled here; only an OWNER can reset it.",
  'mfa.mustEnrollTitle': 'A second factor must be enrolled first',
  'mfa.mustEnrollBody':
    "This account's roles require a second factor. Until one is enrolled and confirmed, every route except this enrollment and sign-out answers 403.",
  'mfa.memberReset': 'Reset MFA',
  'mfa.memberResetTitle': "Reset this person's second factor?",
  'mfa.memberResetBody':
    'The registration is cleared and every session this person holds ends; they enroll again on the next sign-in.',
  'mfa.memberResetDone': 'Second factor reset',
  'mfa.memberEnrolled': 'MFA',

  'me.oidc.title': 'Enterprise sign-in binding',
  'me.oidc.explainer':
    'Bind an enterprise identity ({name}) to the account you are signed in as: the local account is proved first (this session), the issuer second (the redirect you complete). Once bound, enterprise sign-in on the sign-in page opens this account.',
  'me.oidc.privileged':
    'Privileged accounts (OWNER/OPERATOR) are never auto-bound by an email claim - this is their only binding door. Re-binding the same external identity is idempotent; one already bound to another account is refused.',
  'me.oidc.bind': 'Bind enterprise identity',
  'me.oidc.boundNotice':
    'The enterprise identity is bound to this account; enterprise sign-in is available on the sign-in page.',
  'me.oidc.bindFailed':
    'The enterprise binding did not complete: it may have been cancelled, the session changed accounts, or the identity is already bound elsewhere. You can retry; the control-plane log has the reason.',
  'me.oidc.unbindHint':
    'Unbinding and emergency repair are OWNER acts under Organization → Members; they end every session the account holds.',

  'acceptInvite.title': 'Accept invitation',
  'acceptInvite.explainer':
    'Your login name and roles were chosen for you. Choose a password only you know; accepting signs you in.',
  'acceptInvite.password': 'Choose a password',
  'acceptInvite.confirm': 'Type it again',
  'acceptInvite.mismatch': 'The two passwords do not match',
  'acceptInvite.submit': 'Accept and sign in',
  'acceptInvite.cancel': 'Back to sign in',
};
