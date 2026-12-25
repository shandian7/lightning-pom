// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

// screens/upgrades 的文案（English）。命名空间：upgrade, upgrades。
// 键必须与同目录的 messages-zh.ts 一一对应，改这里请同步另一份。

export const upgradesEn = {
  'upgrades.stage.PENDING': 'Pending',
  'upgrades.stage.DOWNLOADING': 'Downloading',
  'upgrades.stage.VERIFYING': 'Verifying',
  'upgrades.stage.STAGED': 'Staged',
  'upgrades.stage.APPLYING': 'Applying',
  'upgrades.stage.SWAPPING': 'Swapping pointer',
  'upgrades.stage.HEALTH_CHECK': 'Health check',
  'upgrades.stage.SUCCEEDED': 'Succeeded',
  'upgrades.stage.FAILED': 'Failed',
  'upgrades.stage.ROLLED_BACK': 'Rolled back',
  'upgrades.stage.CANCELLED': 'Cancelled',
  'upgrade.title': 'Upgrades',
  'upgrade.menu': 'Upgrades',
  'upgrades.check.title': 'Check for updates',
  'upgrades.check.run': 'Check now',
  'upgrades.check.start': 'Upgrade now',
  'upgrades.check.empty': 'Not checked yet',
  'upgrades.check.agentsEmpty': 'This check returned no machine list.',
  'upgrades.check.upToDate': 'Up to date',
  'upgrades.check.available': 'Update available',
  'upgrades.check.unknown': 'Unknown',
  'upgrades.check.behind': 'Behind',
  'upgrades.check.current': 'Current',
  'upgrades.check.latest': 'Latest',
  'upgrades.check.checkedAt': 'Checked at {at}',
  'upgrades.job.title': 'Upgrade progress',
  'upgrades.job.stage': 'Stage',
  'upgrades.job.progress': 'Progress',
  'upgrades.job.version': 'Version',
  'upgrades.job.empty': 'No upgrade jobs yet',
  'upgrades.job.unread': 'Reading upgrade jobs…',
  'upgrade.agentPicker.capped':
    'Showing the first {shown} of {total} machines; search the dropdown by name.',
  'upgrade.section.platform': 'Platform upgrade',
  'upgrade.section.agent': 'Agent upgrades',
  'upgrade.agentPicker.placeholder': 'Choose a machine to upgrade',
  'upgrade.agentPicker.hint': 'Pick a machine, then enter a target version to precheck it.',
  'upgrade.agentPicker.empty': 'No machines to upgrade in this tenant',
  'upgrade.agentPicker.loadedCount': 'Loaded {shown} of {total} machines (up to {limit}).',
  'upgrade.denied': 'No upgrade feature is available to you',
  'upgrades.check.startConfirm': 'Starting the install restarts the platform. Continue?',
};
