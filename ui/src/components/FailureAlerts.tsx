import type { Failure } from '../api/api';
import { FailureAlert, type Reporter } from './FailureAlert';
import { ReconnectBanner } from './ReconnectBanner';

/**
 * The console's alert region: one named slot per read, rendered above whichever surface the session is on.
 * Keeping the map rendering here means the gate and the work console show the same failures the same way, and
 * closing one is a write into the slot that owns it rather than a blanket clear.
 *
 * <p>While the console is waiting out an unreachable platform, the unreachable slots are folded into the one
 * reconnect banner instead of being drawn one per read. Two reasons, and the second is the real one: a
 * restarting platform fails several reads at once, so the region would otherwise fill with the same sentence
 * repeated under different names; and the sentence itself would be wrong, because "check that it is running"
 * is a diagnosis of a fault, not a description of a restart.
 */
export function FailureAlerts(props: {
  failures: Record<string, Failure>;
  report: Reporter;
  /** The console is waiting for the platform to answer; defaults to not waiting, which draws every slot. */
  reconnecting?: boolean;
}) {
  const reconnecting = props.reconnecting ?? false;
  // The same failure can arrive through several reads at once (one outage, one sentence). The inline
  // regions already fold those into one alert; the global region used to draw the same sentence once per
  // owner, which made a single fault look like several.
  const seen = new Set<string>();
  const shown = Object.entries(props.failures)
    .filter(([, answer]) => !(reconnecting && answer.kind === 'unreachable'))
    .filter(([, answer]) => {
      const key = `${answer.kind}|${answer.code ?? ''}|${
        'text' in answer.message ? answer.message.text : answer.message.key
      }`;
      if (seen.has(key)) {
        return false;
      }
      seen.add(key);
      return true;
    });
  return (
    <>
      <ReconnectBanner reconnecting={reconnecting} />
      {shown.map(([owner, answer]) => (
        <FailureAlert key={owner} failure={answer} onClose={() => props.report(owner)(null)} />
      ))}
    </>
  );
}
