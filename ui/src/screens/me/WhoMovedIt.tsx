// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Typography } from 'antd';
import {
  isFailure,
  ACCOUNT_CREATE_ACTION,
  BOOTSTRAP_ACTION,
  PASSWORD_RESET_ACTION,
  type Failure,
  type OwnEvent,
  type OwnTrail,
} from '../../api/api';
import { when } from '../../utils/time';
import { t } from '../../i18n/i18n';

/**
 * Who moved this password, and when - read from the account's own trail, the one audit route a session that owes
 * a change is allowed to use. That exemption is the entire reason this line can exist: the reset is recorded with
 * its actor and its instant, and every other read is refused by the guard that also produced this card, so the
 * explanation of the move sat behind the move.
 *
 * The states below answer different questions and no two of them may share a sentence. "The console could not
 * ask" is not "nobody reset it". "The walk stopped before the beginning" is not "there is no such row" - the
 * walk starts at the newest end of the chain, so what came back is the newest part; an older reset can
 * be beyond the bound, and the newest row here is the newest row the platform has for this account.
 *
 * While the read is in flight this renders nothing: the answer usually arrives within a blink, and a
 * sentence that flashes and is immediately replaced is noise. A read that fails gets its own sentence below; a
 * read that never returns leaves this card without the line, which is quieter than a promise nobody kept.
 */
export function WhoMovedIt(props: { reading: OwnTrail | Failure | null }) {
  if (props.reading === null) {
    return null;
  }
  if (isFailure(props.reading)) {
    return (
      <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
        {t('rotate.trailUnavailable')}
      </Typography.Paragraph>
    );
  }
  const reset = props.reading.events.find((event) => event.action === PASSWORD_RESET_ACTION);
  const handout = props.reading.events.find(
    (event) => event.action === ACCOUNT_CREATE_ACTION || event.action === BOOTSTRAP_ACTION,
  );
  const beyond = props.reading.complete ? null : (
    <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
      {t('rotate.trailTruncated', { read: props.reading.eventsRead })}
    </Typography.Paragraph>
  );

  const lines: string[] = [];
  if (reset !== undefined) {
    const named = reset.actorDisplayName !== null && reset.actorDisplayName.length > 0;
    lines.push(
      named
        ? t('rotate.resetBy', {
            name: reset.actorDisplayName ?? '',
            at: when(reset.occurredAtEpochMillis),
          })
        : t('rotate.resetById', { id: reset.actor, at: when(reset.occurredAtEpochMillis) }),
    );
  }
  if (handout !== undefined) {
    lines.push(handoutSentence(handout));
  }
  if (lines.length === 0) {
    // No reset row and no creation row, and the whole chain was walked: this account owes a change and the read
    // could not reach even the handover. Silence is the right answer here - "no such row" would be a claim about
    // an event type the read may simply not have covered, and the owed explainer above already says the rule.
    return beyond;
  }
  return (
    <>
      {lines.map((sentence, index) => (
        <Typography.Paragraph
          key={sentence}
          style={{ marginBottom: index === lines.length - 1 && beyond === null ? 0 : 4 }}
        >
          {sentence}
        </Typography.Paragraph>
      ))}
      {beyond}
    </>
  );
}

/** Who handed this account its first password - the creation row names a person, the bootstrap row names the deployment. */
function handoutSentence(event: OwnEvent): string {
  if (event.action === BOOTSTRAP_ACTION) {
    return t('rotate.firstPasswordBootstrap');
  }
  const named = event.actorDisplayName !== null && event.actorDisplayName.length > 0;
  return named
    ? t('rotate.firstPasswordBy', {
        name: event.actorDisplayName ?? '',
        at: when(event.occurredAtEpochMillis),
      })
    : t('rotate.firstPasswordById', { id: event.actor, at: when(event.occurredAtEpochMillis) });
}
