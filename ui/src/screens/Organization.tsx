import { Flex, Tabs, Typography } from 'antd';
import { useCallback, useState } from 'react';
import type { Reporter } from '../components/FailureAlert';
import { useHashRoute } from '../hooks/useHashRoute';
import { t } from '../i18n/i18n';
import { AccountsCard } from './organization/AccountsCard';
import { InvitationsCard } from './organization/InvitationsCard';
import { MembersCard } from './organization/MembersCard';
import { RolesCard } from './organization/RolesCard';
import { SessionsCard } from './organization/SessionsCard';
import { TenantsCard } from './organization/TenantsCard';
import { TenantVariablesCard } from './organization/TenantVariablesCard';

/**
 * The organisation screen, split by the job the operator came to do rather than by the route family the
 * backend stores. The tenant switch is global context and lives in the rail; what remains here is the
 * tenant's own reference row plus the three jobs: people, access, and the role/menu model behind them.
 *
 * <p>The section is a screen-owned hash segment, so `#/org/roles` can be linked and survives a reload. The
 * members epoch is the one edge between two cards: creating an account makes the roster read again.
 */
const SECTIONS = ['members', 'access', 'roles', 'settings'] as const;
type Section = (typeof SECTIONS)[number];

function sectionOf(segment: string | undefined): Section {
  return (SECTIONS as readonly string[]).includes(segment ?? '') ? (segment as Section) : 'members';
}

export function OrganizationScreen(props: { report: Reporter }) {
  const { segments, navigate } = useHashRoute('org');
  const section = sectionOf(segments[1]);
  const [membersEpoch, setMembersEpoch] = useState(0);
  const bumpMembers = useCallback(() => setMembersEpoch((value) => value + 1), []);

  const select = (next: string) => {
    navigate(next, true);
    // A JS scroll is outside CSS's reduced-motion reach; an operator who asked the system for less
    // motion gets the jump without the animation.
    const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    window.scrollTo({ top: 0, behavior: reduced ? 'auto' : 'smooth' });
  };

  return (
    <>
      <div className="lp-page-head">
        <div>
          <span className="lp-page-code">{t('shell.code.org')}</span>
          <Typography.Title level={2} className="lp-page-title">
            {t('nav.org')}
          </Typography.Title>
        </div>
      </div>
      <Tabs
        className="lp-page-tabs"
        activeKey={section}
        onChange={select}
        // Tabs stay mounted: switching between members and invitations is not "leave this screen", and
        // destroying the hidden pane dropped its page, its filters and any half-typed form.
        items={[
          {
            key: 'members',
            label: t('org.tabs.members'),
            children: (
              <Flex vertical gap={16}>
                <MembersCard report={props.report} epoch={membersEpoch} />
                <AccountsCard report={props.report} onCreated={bumpMembers} />
              </Flex>
            ),
          },
          {
            key: 'access',
            label: t('org.tabs.access'),
            children: (
              <Flex vertical gap={16}>
                <InvitationsCard report={props.report} />
                <SessionsCard report={props.report} />
              </Flex>
            ),
          },
          {
            key: 'roles',
            label: t('org.tabs.roles'),
            children: <RolesCard report={props.report} />,
          },
          {
            key: 'settings',
            label: t('org.tabs.settings'),
            children: (
              <Flex vertical gap={16}>
                <TenantsCard report={props.report} />
                <TenantVariablesCard report={props.report} />
              </Flex>
            ),
          },
        ]}
      />
    </>
  );
}
