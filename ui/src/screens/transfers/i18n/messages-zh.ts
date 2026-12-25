// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

// screens/transfers 的文案（中文）。命名空间：ledger, pull, push, transfers。
// 键必须与同目录的 messages-en.ts 一一对应，改这里请同步另一份。

export const transfersZh = {
  'transfers.revokedOption': '{name}（已撤销）',
  'ledger.title': '传输台账',
  'ledger.noPushChannel':
    '这一屏没有推送通道：台账是读出来的，不是推过来的。要看它动没动就点刷新；进度那一列读的是"驱动线程最后一次说字节到了"的时刻。',
  'ledger.cancelled': '已告知对方停下',
  'ledger.cancelReason': '取消原因（可空，进审计链）',
  'ledger.loading': '正在取这台机器的台账…',
  'ledger.empty': '这台机器的台账里还没有传输',
  'ledger.direction': '方向',
  'ledger.push': '推出去',
  'ledger.pull': '拉回来',
  'ledger.openedAt': '开始于',
  'ledger.progressAt': '最近字节',
  'ledger.pathDigest': '路径摘要',
  'ledger.updatedAt': '最近被碰（含登记取消）',
  'ledger.progressAtFull': '最近字节到达',
  'ledger.cancelConfirmTitle': '取消这条传输？',
  'ledger.cancelConfirmBody':
    '对方会被告知停下并丢掉它持有的半成品；终态由驱动它的那个线程稍后写下。',
  'ledger.cancelOk': '取消传输',
  'push.title': '推一个文件出去',
  'push.file': '文件',
  'push.choose': '选文件',
  'push.rootId': '根目录',
  'push.needRootId': '请选择机器上暴露的根目录',
  'push.rootExample': '选择根目录',
  'push.path': '落到机器上的相对路径',
  'push.needPath': '要给一个相对路径',
  'push.pathExample': '例如 uploads/report.bin',
  'push.replace': '覆盖同名文件',
  'push.submit': '推送',
  'push.needFile': '先选一个要推的文件',
  'pull.title': '拉一个文件回来',
  'pull.stream': '字节流',
  'pull.needRootId': '请选择根目录',
  'pull.path': '机器上的相对路径',
  'pull.submit': '拉取并下载',
  'pull.done': '拉回 {filename}（{bytes} B）',
  'pull.doneBody':
    '下面这串是浏览器对刚收到的字节算的摘要；拿它和台账里那一行的摘要比，相等才说明路上没换过东西。',

  // 第六屏：租户、成员与账号。这些句子照契约写，不把 204、400 和 403 说成同一件事。
  'ledger.transferId': '传输 ID',
  'push.transferKind': 'multipart',
};
