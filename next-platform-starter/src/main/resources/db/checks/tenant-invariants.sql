-- Copyright 2026 LightningPom contributors
-- SPDX-License-Identifier: Apache-2.0

-- The seven questions worth asking a LightningPom database from outside the application, with no ORM, no
-- tenant header and no code from this repository in the way. The handoff calls these the out-of-band
-- discriminators (its deployment/MySQL section) and re-runs them by hand after every real-engine gate,
-- because they are the acceptance statements for the fixes that moved a rule into a statement's own WHERE:
-- they do not ask whether the guard code ran, they ask whether the disk is now allowed to hold the state.
--
-- Read them as a set. The first number is the population the other six are about; every one after it is
-- expected to be ZERO. A non-zero in any of them is not a report, it is a bug in this product:
--
--   * stranded_tenants      - a tenant has OWNER rows but no OWNER who can still sign in, so nobody can
--                             ever add a person back. The rule now lives in the suspend and revoke
--                             statements instead of a count before them.
--   * chains_with_gaps      - an audit chain that is missing a sequence number, or does not start at 1.
--                             This is the ground that lets the reverse-read page claim "I reached the
--                             founding event"; with holes on disk, that claim is a guess.
--   * heads_not_matching    - a chain_head row that no longer agrees with the newest event of its own
--                             tenant: the head is what every append reads first, so a stale head forks
--                             the chain for the next writer.
--   * orphan_memberships    - a membership row naming an account app_user no longer holds. The roster is
--                             a join of the two tables, so the row either drops out of a tenant's people
--                             with no event explaining it or grants nothing while still being counted; no
--                             suspend/revoke guard can refuse for a person it cannot load.
--   * orphan_transfer_agents- a file_transfer row naming a machine the agent table does not hold. The
--                             transfer can then neither be cancelled through its agent nor answer "what is
--                             moving on this fleet", and V11's rebuild through a temporary name is where a
--                             dangling agent id can outlive its owner.
--   * orphan_session_users  - an operator_session row naming an account app_user does not hold. Sessions
--                             are ended on suspension, so this is the shape an eviction path misses: the
--                             row stays on the online list and its token keeps passing the live check until
--                             the row's own expiry.
--
-- Written against InnoDB, and executed on SQLite too - see
-- src/test/java/com/lightningpom/infra/jdbc/TenantInvariantChecksTest.java, which runs all seven on a migrated
-- schema on every build (no server needed) and then breaks each invariant on purpose to prove the query
-- reports it. The vacuous version of a check like this is the one that always answers zero.
--
-- Deliberately absent: a check that agent.tenant_id exists in tenant. The standalone delivery's bootstrap
-- tenant is a real scope with no tenant row of its own - BootstrapAdminAccount writes the first roster and
-- audit event, not the tenant table - so that question answers one on a healthy fresh install. It is a
-- per-install false positive rather than a guard, and these checks are only useful while all of them can be
-- expected to read zero.
--
-- Nothing here needs write access, and nothing here is used by the application at runtime.

-- 1. tenants_with_owner_rows: how many tenants have at least one row naming an OWNER. The six checks
--    below are only meaningful relative to this number; on a database this product wrote, a fresh install
--    plus one tenant answers 1, and the cluster suite answers 45.
SELECT COUNT(*) AS tenants_with_owner_rows
FROM (
    SELECT DISTINCT tenant_id
    FROM app_membership
    WHERE role = 'OWNER'
) owner_rows;

-- 2. stranded_tenants: of those, the tenants where nobody with the OWNER role can still sign in. Expected: 0.
SELECT COUNT(*) AS stranded_tenants
FROM (
    SELECT m.tenant_id AS stranded_tenant
    FROM app_membership m
    JOIN app_user u ON u.id = m.user_id
    WHERE m.role = 'OWNER'
    GROUP BY m.tenant_id
    HAVING SUM(CASE WHEN u.status = 'ACTIVE' THEN 1 ELSE 0 END) = 0
) without_an_active_owner;

-- 3. chains_with_gaps: tenants whose audit events are not a dense run starting at 1. Expected: 0.
SELECT COUNT(*) AS chains_with_gaps
FROM (
    SELECT tenant_id,
           COUNT(*) AS held,
           MIN(seq) AS first_seq,
           MAX(seq) AS last_seq
    FROM audit_event
    GROUP BY tenant_id
    HAVING COUNT(*) <> MAX(seq) - MIN(seq) + 1
        OR MIN(seq) <> 1
) with_a_hole;

-- 4. heads_not_matching_their_last_event: chain_head rows that disagree with the newest event of their own
--    tenant, either because the row they point at is gone or because its hash is different. Expected: 0.
SELECT COUNT(*) AS heads_not_matching_their_last_event
FROM chain_head h
LEFT JOIN audit_event e ON e.tenant_id = h.tenant_id AND e.seq = h.seq
WHERE e.tenant_id IS NULL
    OR e.hash <> h.last_hash;

-- 5. orphan_memberships: membership rows whose app_user row is missing. Expected: 0. The roster read joins
--    these two tables, so a dangling membership is a person who is half-counted: either absent from the
--    tenant's people with nothing on the chain to explain it, or present enough to be counted while a
--    suspend/revoke guard that loads the account cannot refuse for them.
SELECT COUNT(*) AS orphan_memberships
FROM app_membership m
LEFT JOIN app_user u ON u.id = m.user_id
WHERE u.id IS NULL;

-- 6. orphan_transfer_agents: transfer rows whose agent row is missing from the same tenant. Expected: 0.
--    A transfer is operational state with a lifetime; the agent row it names is what a cancel travels
--    through and what makes "what is moving on that machine" answerable. The join carries the tenant
--    because agent's key is (tenant_id, id): an id alone would let another tenant's machine satisfy it.
SELECT COUNT(*) AS orphan_transfer_agents
FROM file_transfer t
LEFT JOIN agent a ON a.tenant_id = t.tenant_id AND a.id = t.agent_id
WHERE a.id IS NULL;

-- 7. orphan_session_users: operator_session rows whose account is missing. Expected: 0. A session is ended
--    when the account is suspended or deleted, so a row that outlives its account is exactly the eviction
--    path that missed it: the row would still be listed online and its token still passes the live check.
SELECT COUNT(*) AS orphan_session_users
FROM operator_session s
LEFT JOIN app_user u ON u.id = s.user_id
WHERE u.id IS NULL;
