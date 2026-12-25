// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect, useState } from 'react';
import { isFailure, listAlertEvents, listOpsUpgrades } from '../api/api';

/** The rail's status dots refresh on a slow clock: they are ambient awareness, not live telemetry. */
const RAIL_STATUS_POLL_MILLIS = 30_000;
/** One page of recent events is enough to know whether anything is still FIRING. */
const EVENT_PROBE_SIZE = 50;

export type RailStatus = { alertActive: boolean; upgradeAvailable: boolean };

/**
 * Whether the navigation should carry its two dots: an alert that is still FIRING, and an agent with a
 * newer version available. Both reads fail quietly - the rail is chrome, never the place an outage is
 * reported - so a dead read simply leaves the dot off until the next pass.
 *
 * The firing check reads the newest events rather than counting pages: the backend will grow an exact
 * active count later (activeFiring), and this probe already answers "is there at least one".
 */
export function useRailStatus(): RailStatus {
  const [status, setStatus] = useState<RailStatus>({
    alertActive: false,
    upgradeAvailable: false,
  });

  useEffect(() => {
    let cancelled = false;
    // The two probes share no state and both fail quietly, so they run in parallel: a slow event
    // page no longer delays the upgrade dot by one RTT on every pass.
    const readEvents = async () => {
      try {
        const events = await listAlertEvents(null, 1, EVENT_PROBE_SIZE);
        if (!cancelled && !isFailure(events)) {
          // A mock or a proxy can answer with a body that is not the expected page shape; an absent
          // records array reads as "nothing firing" rather than throwing into the render.
          setStatus((current) => ({
            ...current,
            alertActive: (events.records ?? []).some((event) => event.state === 'FIRING'),
          }));
        }
      } catch {
        // Quiet by design; the next pass tries again.
      }
    };
    const readUpgrades = async () => {
      try {
        const upgrades = await listOpsUpgrades();
        if (!cancelled && !isFailure(upgrades)) {
          setStatus((current) => ({
            ...current,
            upgradeAvailable: Array.isArray(upgrades) && upgrades.length > 0,
          }));
        }
      } catch {
        // Same bargain as the event probe.
      }
    };
    const read = async () => {
      await Promise.all([readEvents(), readUpgrades()]);
    };
    // The dots are ambient awareness, not first paint: let the screen's own reads go first, then probe,
    // then keep the slow clock.
    const first = setTimeout(() => void read(), 0);
    const timer = setInterval(() => void read(), RAIL_STATUS_POLL_MILLIS);
    return () => {
      cancelled = true;
      clearTimeout(first);
      clearInterval(timer);
    };
  }, []);

  return status;
}
