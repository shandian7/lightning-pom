// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

// screens/me 的文案（中文）。命名空间：acceptInvite, account, me, mfa, mfaVerify, rotate, signIn, who。
// 键必须与同目录的 messages-en.ts 一一对应，改这里请同步另一份。

export const meZh = {
  'account.owingPasswordChange': '欠改口令',

  signIn: '登录',
  'signIn.tenant': '租户',
  'signIn.tenantStandalone': '独立部署（STANDALONE）',
  'signIn.loginName': '登录名',
  'signIn.password': '口令',
  'signIn.capsLock': '大写锁定已开启，口令会按大写输入',
  'signIn.submit': '进入控制台',
  'signIn.forgotHint': '忘记口令？联系本部署的管理员重置。',
  'signIn.needLoginName': '请填写登录名',
  'signIn.needPassword': '请填写口令',
  'signIn.codeTitle': '输入验证码',
  'signIn.codeExplainer':
    '这个账号有二次验证。填写验证器当前显示的六位数字，口令会用同一份再验一次。',
  'signIn.code': '六位验证码',
  'signIn.needCode': '请填写六位验证码',
  'signIn.submitCode': '验证并登录',
  'signIn.back': '返回上一步',
  'signIn.oidcDivider': '或',
  'signIn.oidc': '使用 {name} 登录',
  'signIn.oidcFailed': '企业登录没有完成。可以重试，或用上面的口令登录。',
  'signIn.optionsUnread':
    '登录选项（企业登录 / 租户列表）没有读出来；可以先用口令登录，或重试这一读。',
  'mfaVerify.title': '完成二次验证',
  'mfaVerify.explainer': '企业登录已经确认了你是谁，这个账号还要求一次验证器里的六位码。',
  'mfaVerify.code': '六位验证码',
  'mfaVerify.needCode': '请填写六位验证码',
  'mfaVerify.submit': '验证并进入',
  'mfaVerify.invalid': '验证码不对，请重新输入',
  'mfaVerify.replayed': '这个验证码已经用过了，等验证器换下一个',
  'mfaVerify.signOut': '退出',
  'rotate.title': '必须先更改口令',
  'rotate.explainer':
    '这个账号的口令是别人替你设的。在它被换掉之前，除了登录与这次改口令本身，每个接口都回 403。',
  'rotate.explainerRefused':
    '这个口令在你使用期间被管理员重置了。换成你自己的一条之前，除了登录与这次改口令本身，每个接口都会回 403——你刚读到的那条被拒的答复说的就是这件事。',
  'rotate.trailUnavailable': '这一问现在没有答案——这不等于没人动过你的口令。',
  'rotate.trailTruncated':
    '这一次只从链的末尾往回读到 {read} 条，更早的改动可能还在没读到的那一段里。',
  'rotate.resetBy': '是 {name} 在 {at} 重置了你的口令。',
  'rotate.resetById': '是账号 {id} 在 {at} 重置了你的口令——这次部署里已经查不到这个账号的名字。',
  'rotate.firstPasswordBy': '是 {name} 在 {at} 把这个账号的第一道口令交给你的。',
  'rotate.firstPasswordById':
    '是账号 {id} 在 {at} 把这个账号的第一道口令交给你——这次部署里已经查不到这个账号的名字。',
  'rotate.firstPasswordBootstrap': '这个账号是部署引导出来的，第一道口令来自部署时的配置。',
  'rotate.current': '当前口令',
  'rotate.next': '新口令',
  'rotate.needCurrent': '请填写当前口令',
  'rotate.needNext': '请填写新口令',
  'rotate.submit': '更改口令',
  'who.title': '已登录',
  'who.signOut': '退出',
  'who.operator': '操作员',
  'who.tenant': '当前租户',
  'who.roles': '角色',
  'who.explainer':
    '机器、命令与中止，以及审计链与运维摘要，都在左边那一栏；每一条走的都是同一份契约（见 docs/API.md）。',
  'me.trailTitle': '这个账号名下记着的事',
  'me.trail.empty': '这个账号还没有记录。',
  'me.trailAction': '动作',
  'me.trailAt': '时刻',
  'me.trailBy': '执行人',
  'me.trailTruncated':
    '这一次只从链的末尾往回读到 {read} 条，所以更旧的事可能还在没读到的那一段里。',
  'me.trailUnavailable': '这份记录现在读不到。',

  'mfa.title': '二次验证',
  'mfa.explainer':
    '二次验证默认关闭。只有你主动登记并确认验证器后，登录时才需要六位验证码；同一个码只能使用一次。',
  'mfa.loading': '正在读二次验证状态…',
  'mfa.unread': '没读到二次验证状态',
  'mfa.enrolled': '已开启',
  'mfa.notEnrolled': '未开启',
  'mfa.required': '部署策略要求开启',
  'mfa.optional': '由你自行开启',
  'mfa.enroll': '开启二次验证',
  'mfa.retry': '重试登记',
  'mfa.enrollExplainer':
    '把下面这串密钥手动输进验证器，或复制 otpauth 链接；确认一个六位码后才会生效。',
  'mfa.secret': '密钥',
  'mfa.uri': 'otpauth 链接',
  'mfa.code': '六位验证码',
  'mfa.codeHint': '验证器里当前显示的六位数字',
  'mfa.needCode': '请填写六位验证码',
  'mfa.activate': '确认并启用',
  'mfa.activated': '二次验证已启用',
  'mfa.disable': '关闭二次验证',
  'mfa.disableBody': '需要当前验证码。关闭后这个账号的下一次登录不再要求二次验证。',
  'mfa.disabled': '二次验证已关闭',
  'mfa.requiredCannotDisable': '这个账号的角色要求二次验证，不能关闭；只有 OWNER 能重置它。',
  'mfa.mustEnrollTitle': '必须先登记二次验证',
  'mfa.mustEnrollBody':
    '这个账号的角色要求二次验证。登记并确认一个验证码之前，除了登记本身与退出，其他接口都会回 403。',
  'mfa.memberReset': '重置 MFA',
  'mfa.memberResetTitle': '重置这个人的二次验证？',
  'mfa.memberResetBody': '清掉登记并结束这个人所有会话；本人下次登录要重新登记。',
  'mfa.memberResetDone': '二次验证已重置',
  'mfa.memberEnrolled': 'MFA',

  'me.oidc.title': '企业登录绑定',
  'me.oidc.explainer':
    '把企业身份（{name}）绑到当前账号：先证本地账号（本会话），再证 IdP（跳转完成）。绑定后可在登录页用企业登录进入本账号。',
  'me.oidc.privileged':
    '特权账号（OWNER/OPERATOR）不会按邮箱声明自动绑定，只能走这里；同一外部身份重复绑定是幂等的，已绑在别的账号上会被拒绝。',
  'me.oidc.bind': '绑定企业身份',
  'me.oidc.boundNotice': '企业身份已绑定到当前账号；下次可在登录页用企业登录。',
  'me.oidc.bindFailed':
    '企业身份绑定没有完成：可能中途取消、会话换了账号，或该身份已绑在别的账号上。可以重试；原因在控制面日志里。',
  'me.oidc.unbindHint': '解绑与应急纠错由 OWNER 在「组织 → 成员」里操作，会结束该账号的全部会话。',

  'acceptInvite.title': '接受邀请',
  'acceptInvite.explainer':
    '对方已经为你定好登录名与角色。设置一个只有你知道的口令，接受后你会直接登录。',
  'acceptInvite.password': '设置口令',
  'acceptInvite.confirm': '再输一次',
  'acceptInvite.mismatch': '两次输入的口令不一样',
  'acceptInvite.submit': '接受并登录',
  'acceptInvite.cancel': '返回登录',
};
