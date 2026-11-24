import type { ReactNode } from 'react';
import type { PermissionView } from '../api/api';
import { PermissionProvider } from '../permissions/PermissionProvider';

// Production mounts every screen inside a PermissionProvider, and the fallback outside one fails closed. A
// screen test that renders bare therefore has to supply the permissions its buttons gate on, the same way
// production does. This grants the whole console surface so a test can exercise any write without naming
// each role; a test about a refusal supplies its own narrower loader instead.
const ALL_ACTIONS = [
  'ABORT_COMMAND',
  'CANCEL_TRANSFER',
  'CREATE_ENROLLMENT_CODE',
  'CREATE_TENANT',
  'DISPATCH_COMMAND',
  'EVICT_SESSION',
  'MANAGE_AGENT_LABELS',
  'MANAGE_ALERTS',
  'MANAGE_ALERT_CHANNELS',
  'MANAGE_ASSETS',
  'MANAGE_BUILDS',
  'MANAGE_BUILD_REPOSITORY',
  'MANAGE_DOCKER',
  'MANAGE_DOCKER_REGISTRY',
  'MANAGE_DOCKER_SWARM_CLUSTER',
  'MANAGE_DOCKER_SWARM_SERVICE',
  'MANAGE_FILES',
  'MANAGE_IDENTITIES',
  'MANAGE_INVITATIONS',
  'MANAGE_MEMBERSHIP',
  'MANAGE_RELEASE_ROLLBACK',
  'MANAGE_SCRIPTS',
  'MANAGE_SERVICES',
  'MANAGE_TENANT_VARIABLES',
  'MANAGE_USER_STATUS',
  'OPEN_TERMINAL',
  'PROVISION_USER',
  'PULL_FILE',
  'PUSH_FILE',
  'READ_AGENTS',
  'READ_ALERTS',
  'READ_ASSETS',
  'READ_AUDIT',
  'READ_BUILDS',
  'READ_COMMANDS',
  'READ_DOCKER',
  'READ_FILES',
  'READ_MEMBERSHIP',
  'READ_SCRIPTS',
  'READ_SESSIONS',
  'READ_TRANSFERS',
  'RESET_MEMBER_MFA',
  'RESET_MEMBER_PASSWORD',
  'REVOKE_AGENT',
];

const ALL_MENUS = [
  'home',
  'agents',
  'assets',
  'scripts',
  'builds',
  'registries',
  'audit',
  'org',
  'me',
  'alerts',
  'agents.enroll',
  'agents.revoke',
  'agents.dispatch',
  'agents.abort',
  'assets.create',
  'assets.files',
  'assets.terminal',
  'scripts.create',
  'builds.create',
  'builds.run',
  'builds.cancel',
  'builds.rollback',
  'registries.create',
  'registries.delete',
  'transfers.cancel',
  'org.invite',
  'org.roles',
  'alerts.rule.write',
  'alerts.channel.write',
  'alerts.delivery.resend',
];

const ALL_BUTTONS = [
  'agents.abort',
  'agents.dispatch',
  'agents.enroll',
  'agents.revoke',
  'assets.create',
  'assets.files',
  'assets.terminal',
  'builds.cancel',
  'builds.create',
  'builds.rollback',
  'builds.run',
  'registries.create',
  'registries.delete',
  'org.invite',
  'org.roles',
  'scripts.create',
  'transfers.cancel',
  'alerts.rule.write',
  'alerts.channel.write',
  'alerts.delivery.resend',
];

export const PERMISSIVE: PermissionView = {
  userId: 'test-operator',
  tenantId: 't-1',
  platformAdmin: true,
  roles: [],
  actions: ALL_ACTIONS,
  menus: ALL_MENUS,
  buttons: ALL_BUTTONS,
  scopes: {},
};

/** Wraps a screen the way production does, granting the whole surface so gated buttons render. */
export function GrantAll(props: { children: ReactNode }) {
  return (
    <PermissionProvider tenant="t-1" loader={async () => PERMISSIVE}>
      {props.children}
    </PermissionProvider>
  );
}
