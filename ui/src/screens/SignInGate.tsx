import { ThunderboltOutlined } from '@ant-design/icons';
import { Layout } from 'antd';
import type { Failure, SignInCredentials } from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { FailureAlerts } from '../components/FailureAlerts';
import type { GateScreen } from '../hooks/useSessionMachine';
import { AcceptInviteCard } from './me/AcceptInviteCard';
import { MfaEnrollCard } from './me/MfaEnrollCard';
import { RotateCard } from './me/RotateCard';
import { SignInCard, type SignInOutcome } from './me/SignInCard';
import { VerifyMfaCard, type VerifyOutcome } from './me/VerifyMfaCard';

/**
 * The signed-out half of the console: one card for the one thing this session can do next. Which card it is
 * comes from the session machine's stage, so the gate never guesses - a session that owes a password change
 * cannot be shown the sign-in form, and a session that only awaits a second factor gets the verification
 * card rather than an alert.
 */
export function SignInGate(props: {
  screen: GateScreen;
  busy: boolean;
  inviteCode: string | null;
  lastTenant: string | null;
  /** The console is waiting for a platform that stopped answering; see `components/FailureAlerts`. */
  reconnecting: boolean;
  failures: Record<string, Failure>;
  report: Reporter;
  onSignIn: (values: SignInCredentials, code?: string) => Promise<SignInOutcome>;
  onAcceptInvite: (password: string) => Promise<'signedIn' | 'failed'>;
  onDiscardInvite: () => void;
  onRotate: (values: { current: string; next: string }) => Promise<void>;
  onMfaEnrolled: () => Promise<void>;
  onVerifyMfa: (code: string) => Promise<VerifyOutcome>;
  onSignOut: () => Promise<void>;
}) {
  return (
    <Layout.Content className="lp-gate">
      <div className="lp-gate-inner">
        <div className="lp-gate-brand" aria-hidden="true">
          <ThunderboltOutlined />
        </div>
        <FailureAlerts
          failures={props.failures}
          report={props.report}
          reconnecting={props.reconnecting}
        />
        {props.screen.stage === 'signedOut' ? (
          props.inviteCode === null ? (
            <SignInCard
              busy={props.busy}
              initialTenant={props.lastTenant}
              onSignIn={props.onSignIn}
            />
          ) : (
            <AcceptInviteCard
              code={props.inviteCode}
              busy={props.busy}
              onAccept={props.onAcceptInvite}
              onCancel={props.onDiscardInvite}
            />
          )
        ) : props.screen.stage === 'mustRotate' ? (
          <RotateCard busy={props.busy} why={props.screen.why} onRotate={props.onRotate} />
        ) : props.screen.stage === 'mustEnrollMfa' ? (
          <MfaEnrollCard report={props.report} onEnrolled={props.onMfaEnrolled} />
        ) : (
          <VerifyMfaCard
            busy={props.busy}
            onVerify={props.onVerifyMfa}
            onSignOut={() => void props.onSignOut()}
          />
        )}
      </div>
    </Layout.Content>
  );
}
