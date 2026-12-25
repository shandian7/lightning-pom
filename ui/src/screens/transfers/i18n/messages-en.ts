// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

// screens/transfers 的文案（English）。命名空间：ledger, pull, push, transfers。
// 键必须与同目录的 messages-zh.ts 一一对应，改这里请同步另一份。

export const transfersEn = {
  'transfers.revokedOption': '{name} (revoked)',
  'ledger.title': 'Transfer ledger',
  'ledger.noPushChannel':
    'This screen has no push channel: the ledger is read, not pushed. Press refresh to see whether it moved; the progress column reads the instant the driving thread last said bytes arrived.',
  'ledger.cancelled': 'The other side has been told to stop',
  'ledger.cancelReason': 'Cancel reason (optional, goes into the audit chain)',
  'ledger.loading': "Fetching this machine's ledger…",
  'ledger.empty': "This machine's ledger has no transfers yet",
  'ledger.direction': 'Direction',
  'ledger.push': 'Pushed out',
  'ledger.pull': 'Pulled back',
  'ledger.openedAt': 'Opened at',
  'ledger.progressAt': 'Last bytes',
  'ledger.pathDigest': 'Path digest',
  'ledger.updatedAt': 'Last touched (including a filed cancel)',
  'ledger.progressAtFull': 'Last bytes arrived',
  'ledger.cancelConfirmTitle': 'Cancel this transfer?',
  'ledger.cancelConfirmBody':
    'The other side is told to stop and to discard the partial file it holds; the final state is written later by the thread driving it.',
  'ledger.cancelOk': 'Cancel transfer',
  'push.title': 'Push a file out',
  'push.file': 'File',
  'push.choose': 'Choose a file',
  'push.rootId': 'Root',
  'push.needRootId': 'Select a root exposed by the machine',
  'push.rootExample': 'Select a root',
  'push.path': 'Relative path to land on the machine',
  'push.needPath': 'Give a relative path',
  'push.pathExample': 'for example uploads/report.bin',
  'push.replace': 'Overwrite a file of the same name',
  'push.submit': 'Push',
  'push.needFile': 'Choose a file to push first',
  'pull.title': 'Pull a file back',
  'pull.stream': 'Byte stream',
  'pull.needRootId': 'Select a root',
  'pull.path': 'Relative path on the machine',
  'pull.submit': 'Pull and download',
  'pull.done': 'Pulled back {filename} ({bytes} B)',
  'pull.doneBody':
    'The string below is the digest the browser computed over the bytes it just received; compare it with the digest on that ledger row - only equality shows nothing was swapped on the way.',

  'ledger.transferId': 'Transfer ID',
  'push.transferKind': 'multipart',
};
