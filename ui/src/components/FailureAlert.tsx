import { Alert } from 'antd';
import { useEffect, useRef } from 'react';
import type { Failure } from '../api/api';
import { resolve } from '../i18n/i18n';

/**
 * A named answer slot per read. `report('ops')` hands back the one callback that owns that slot, and it is the
 * same callback every render - a screen reloads when the callback it is handed changes, so an unstable factory
 * here would put every card into a fetch loop.
 */
export type Reporter = (owner: string) => (answer: Failure | null) => void;

/**
 * One place where a Failure becomes something an operator can read. A sentence that arrived from elsewhere is
 * shown as it came and never parsed; one of ours is resolved here at render time, which is what lets an alert
 * already on screen follow a language switch instead of staying in the language the request failed in.
 *
 * The third line is the machine code itself, not a sentence: it is what an operator reads out to whoever is
 * asked about the failure, and it is the only part of this alert that is the same in every language.
 *
 * The scroll is not decoration: this alert renders above the fold on the machine screen, where the forms that
 * fail are at the bottom of a long page. An error nobody sees is an error that did not happen. But an operator
 * who is already reading the top of the screen - the previous alert still up - is not served by being yanked
 * off a long table mid-read, so the jump only happens when the fresh alert lands outside the viewport.
 */
export function FailureAlert(props: { failure: Failure; onClose: () => void }) {
  const { failure } = props;
  const alertRef = useRef<HTMLDivElement>(null);
  // The failure object is the trigger, not an input: a new failure has to scroll again, and the effect body
  // reads nothing else. Biome's "unnecessary dependency" half is off in biome.json for exactly this shape.
  useEffect(() => {
    const alert = alertRef.current;
    if (alert !== null) {
      const rect = alert.getBoundingClientRect();
      if (rect.bottom >= 0 && rect.top <= window.innerHeight) {
        return;
      }
    }
    window.scrollTo({ top: 0 });
  }, [failure]);
  const tone = failure.kind === 'unreachable' || failure.kind === 'agent' ? 'warning' : 'error';
  // The operator's own sentence (detail) leads; the contract's sentence drops to a quiet second line when
  // both exist. With no detail of ours, the contract's words are the only line.
  const lead = failure.detail ? resolve(failure.detail) : resolve(failure.message);
  const secondary = failure.detail ? resolve(failure.message) : null;
  return (
    <div ref={alertRef}>
      <Alert
        className={`lp-failure lp-failure--${tone}`}
        type={tone}
        showIcon
        closable
        title={
          <>
            <span className="lp-failure-lead">{lead}</span>
            {failure.code !== null ? <code className="lp-failure-code">{failure.code}</code> : null}
          </>
        }
        description={secondary ?? undefined}
        style={{ marginBottom: 16 }}
        onClose={props.onClose}
      />
    </div>
  );
}
