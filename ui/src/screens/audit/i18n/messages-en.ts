// screens/audit 的文案（English）。命名空间：audit, chain, ops, usage。
// 键必须与同目录的 messages-zh.ts 一一对应，改这里请同步另一份。

export const auditEn = {
  'audit.tabs.ops': 'Operations summary',
  'audit.tabs.usage': 'Usage',
  'audit.tabs.chain': 'Audit chain',
  'usage.title': 'Usage',
  'usage.agents': 'Machines',
  'usage.scripts': 'Scripts',
  'usage.builds': 'Builds',
  'usage.transfers': 'Transfers',
  'usage.alerts': 'Alerts',
  'usage.day': 'Day (UTC)',
  'usage.empty': 'No usage reading yet',
  'usage.explainer':
    'Counted by UTC day; builds, transfers and alerts are read-time aggregates over their event tables, not a second counter.',
  'ops.title': 'Operations summary',
  'ops.mode.summary': 'Summary',
  'ops.mode.watch': 'Watch',
  'ops.watchExplainer':
    'The watch view drops the four account numbers - members, usable owners, accounts that cannot sign in, and passwords still owed. It is the machine-facing polling surface, so it updates when read, not by push.',
  'ops.staleMinutes': 'Minutes of silence that count as stale',
  'ops.stalledMax': 'Stalled transfer ceiling (empty = not judged)',
  'ops.cancelRequestedMax': 'Cancel-requested ceiling (empty = not judged)',
  'ops.submit': 'Take this summary',
  'ops.loading': 'Asking the control plane about itself…',
  'ops.noReading': 'No reading yet',
  'ops.floorNotice':
    'The three transfer counts below are lower bounds, not exact values: a machine whose window filled up stops counting. That is how the contract answers.',
  'ops.accounts': 'Accounts',
  'ops.members': 'Members',
  'ops.activeOwners': 'Usable OWNERs',
  'ops.cannotSignIn': 'Cannot sign in',
  'ops.ownerExplainer':
    "These two numbers are placed side by side: a tenant with machines ({agents}) and zero usable OWNERs has nobody who can administer it. This page lays the problem out and does not judge for the operator - the writer explicitly said that zero OWNERs is guaranteed by that write's own guard.",
  'ops.machinesTitle': 'Machines (silence window {minutes} minutes)',
  'ops.stale': 'Stale',
  'ops.transfers': 'Transfers',
  'ops.inFlight': 'In flight',
  'ops.cancelRequested': 'Cancel requested',
  'ops.stalledInFlight': 'Stalled in flight',
  'ops.expiredInstructions':
    'Filed stop instructions this instance dropped on its last prune: {count} (not a fleet total, and not "how many are about to expire")',
  'ops.auditGaps':
    'Audit rows this instance lost: {count} (the command already ran, but its bookkeeping rolled back; a chain check cannot see it, and a restart clears the count)',
  'ops.judgedClean': 'Both ceilings were asked about and neither was exceeded',
  'ops.unjudged':
    'Nothing was judged, because nobody asked about a threshold - that is not the same as "all normal". Fill in the two ceilings above to ask.',

  'chain.title': 'Audit chain',
  'chain.older': '50 older rows',
  'chain.pageIntact': 'The page just fetched matches',
  'chain.brokenAt': 'The chain breaks at seq {seq}',
  'chain.healthLoading': 'Still asking about the whole chain…',
  'chain.health': 'Whole chain: {events} rows, {verdict}{broken}',
  'chain.brokenClause': ', broken at seq {seq}',
  'chain.allWalked': 'every row walked and matched',
  'chain.stoppedAtLimit':
    'stopped at the limit, which is not the same as the whole chain being verified',
  'chain.mode.tail': 'Newest first',
  'chain.mode.head': 'From the head',
  'chain.headNext': 'Read forward',
  'chain.headExplainer':
    'The forward reader starts at seq 0 and walks the chain in order; it is the same chain as "newest first", entered from the other end.',
  'chain.headEmpty': 'The chain head has no entries yet',
  'chain.unread': 'The audit chain could not be read',
  'chain.coverage':
    "This verdict covers only the rows the console has read - paging backwards anchors on the previous row's hash, and rows older than the page bottom were never read. Expand a row to see its full detail and both hashes.",
  'chain.loading': 'Fetching the bottom of the chain…',
  'chain.empty': "This tenant's chain has no events yet",
  'chain.occurredAt': 'Instant',
  'chain.actor': 'Actor',
  'chain.action': 'Action',
  'chain.target': 'Target',
  'chain.hash': 'Hash',
  'chain.eventId': 'Event id',
  'chain.rowHash': "This row's hash",
  'chain.prevHash': "Previous row's hash",
  'chain.noCursor': 'This page carries no usable seq, so there is no cursor to page from',
  'chain.jump': 'Go',
  'chain.back': 'Back to where I was',
  'chain.jumpPlaceholder': 'Jump to seq',
  'chain.jumpEmpty': 'No row was read at that seq; it may be past the end of the chain',
  'chain.segment': 'Segments {range} of {total}',
  'chain.segmentNoTotal': 'Segment {range}',

  'chain.seq': 'seq',
};
