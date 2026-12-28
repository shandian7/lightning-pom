// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback } from 'react';
import {
  acceptInvitation,
  isFailure,
  readSession,
  rotatePassword,
  signIn,
  signOut,
  unreachableFailure,
  verifyMfaCode,
  type Failure,
  type Principal,
  type SignInCredentials,
} from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import type { VerifyOutcome } from '../screens/me/VerifyMfaCard';
import { clearUrlQuery, type Screen } from './sessionMachineModel';

/**
 * The session state machine's actions: sign-in and its second halves, the invitation, sign-out, the
 * reconnect replay and the tenant switch. Transitions that land a session delegate to `show`.
 */
export function useSessionActions(options: {
  inviteCode: string | null;
  setInviteCode: (code: string | null) => void;
  report: Reporter;
  show: (answer: Principal | Failure) => boolean;
  landing: (who: Principal) => Screen;
  setScreen: (screen: Screen | ((current: Screen) => Screen)) => void;
  setBusy: (busy: boolean) => void;
  setOidcBound: (bound: boolean) => void;
}) {
  const { inviteCode, setInviteCode, report, show, landing, setScreen, setBusy, setOidcBound } =
    options;

  /**
   * The reconnect wait's second half. `clearUnreachable` has already dropped the alerts the restart caused;
   * this re-reads the session itself. A server that still knows the session lands the tab back where it was,
   * a refused one returns to the gate, and an unanswered one only reports - the wait is still running, and
   * throwing away the screen the operator is reading would be a claim the probe did not make.
   */
  const onReconnected = useCallback(async () => {
    try {
      show(await readSession());
    } catch (error) {
      show(unreachableFailure(error));
    }
  }, [show]);

  const onSignIn = useCallback(
    async (values: SignInCredentials, code?: string): Promise<'signedIn' | 'mfa' | 'failed'> => {
      setBusy(true);
      const answer = await signIn(values, code);
      setBusy(false);
      if (!isFailure(answer) && 'mfaRequired' in answer) {
        return 'mfa';
      }
      return show(answer) ? 'signedIn' : 'failed';
    },
    [setBusy, show],
  );

  const onRotate = useCallback(
    async (values: { current: string; next: string }) => {
      setBusy(true);
      show(await rotatePassword(values.current, values.next));
      setBusy(false);
    },
    [setBusy, show],
  );

  /**
   * Activation keeps the current session, so the next read is the same session with the flag lifted. A failure
   * here means the session is no longer something the console can vouch for, and the sign-in screen is the only
   * state that claims nothing.
   */
  const onMfaEnrolled = useCallback(async () => {
    const answer = await readSession();
    if (isFailure(answer)) {
      report('session')(answer);
      setScreen({ stage: 'signedOut' });
      return;
    }
    report('session')(null);
    setScreen(landing(answer));
  }, [landing, report, setScreen]);

  /**
   * One verification attempt. The card names the two refusals it can explain; anything else is reported through
   * the same alert region the rest of the console uses. `MFA_NOT_PENDING` means the session moved on (another tab
   * verified, or it was reset), so the honest answer is another `/session` read rather than a local guess.
   */
  const onVerifyMfa = useCallback(
    async (code: string): Promise<VerifyOutcome> => {
      setBusy(true);
      const refused = await verifyMfaCode(code);
      if (refused !== null) {
        if (refused.code === 'MFA_INVALID') {
          setBusy(false);
          return 'invalid';
        }
        if (refused.code === 'MFA_REPLAYED') {
          setBusy(false);
          return 'replayed';
        }
        report('session')(refused);
        if (refused.code === 'MFA_NOT_PENDING') {
          const answer = await readSession();
          if (isFailure(answer)) {
            setScreen({ stage: 'signedOut' });
          } else {
            setScreen(landing(answer));
          }
        }
        setBusy(false);
        return 'failed';
      }
      const answer = await readSession();
      setBusy(false);
      if (isFailure(answer)) {
        report('session')(answer);
        setScreen({ stage: 'signedOut' });
        return 'failed';
      }
      report('session')(null);
      setScreen(landing(answer));
      return 'ok';
    },
    [landing, report, setBusy, setScreen],
  );

  /**
   * Accepting both creates the account and opens the session on the control plane, so the answer is the same
   * Principal every other sign-in returns and the same landing rules apply: an invited OPERATOR meets the MFA
   * enrollment gate before any work route opens. The URL is cleared before the landing so a reload cannot
   * present a secret that has already been spent.
   */
  const onAcceptInvite = useCallback(
    async (password: string): Promise<'signedIn' | 'failed'> => {
      if (inviteCode === null) {
        return 'failed';
      }
      setBusy(true);
      const answer = await acceptInvitation(inviteCode, password);
      setBusy(false);
      if (isFailure(answer)) {
        report('invite')(answer);
        return 'failed';
      }
      report('invite')(null);
      clearUrlQuery();
      setInviteCode(null);
      return show(answer) ? 'signedIn' : 'failed';
    },
    [inviteCode, report, setBusy, setInviteCode, show],
  );

  const onDiscardInvite = useCallback(() => {
    clearUrlQuery();
    setInviteCode(null);
  }, [setInviteCode]);

  const onSignOut = useCallback(async () => {
    const refused = await signOut();
    if (refused !== null) {
      // Staying on the signed-in screen is the honest answer: nothing proved the session ended.
      report('session')(refused);
      return;
    }
    report('session')(null);
    setOidcBound(false);
    setScreen({ stage: 'signedOut' });
  }, [report, setOidcBound, setScreen]);

  /**
   * A tenant switch is not a local UI state change: the control plane changes the session id and the
   * caller holds different roles there. Re-read /session so the Principal on screen is the one the
   * server will enforce; the sixth screen is keyed by that tenant, so every card remounts and reads
   * against the tenant it now actually stands in instead of keeping the old tenant's rows.
   *
   * When that re-read fails the old Principal is no longer something this console can vouch for - the
   * server has already moved. The sign-in screen is the only state that claims nothing: the failure
   * alert travels with it, and signing in again re-establishes who the session is now.
   */
  const onTenantChanged = useCallback(async () => {
    if (!show(await readSession())) {
      setScreen({ stage: 'signedOut' });
    }
  }, [setScreen, show]);

  return {
    onReconnected,
    onSignIn,
    onRotate,
    onMfaEnrolled,
    onVerifyMfa,
    onAcceptInvite,
    onDiscardInvite,
    onSignOut,
    onTenantChanged,
  };
}
