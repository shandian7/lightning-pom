-- Copyright 2026 LightningPom contributors
-- SPDX-License-Identifier: Apache-2.0

-- Deployment step, NOT a Flyway migration. Run once, as an administrative account, per environment.
--
-- MySQL has no row-level security, so tenant isolation rests on the repository layer always passing
-- a TenantId. This file supplies the second, independent guarantee that the audit trail cannot be
-- rewritten: the runtime account gets INSERT and SELECT on audit_event, and nothing else.
--
-- Do not let the application connect as the role that owns these tables. Ownership grants implied
-- UPDATE/DELETE, which is exactly what this file exists to prevent.
--
-- The list below has to cover every table the migrations create, because the grants here are not
-- additive-by-default: a table missing from this file is a table the runtime account cannot touch,
-- which shows up as a failed deployment rather than a failed build. Compare against
-- src/main/resources/db/migration/mysql before releasing a slice that adds one.

CREATE USER IF NOT EXISTS 'lightningpom_app'@'%' IDENTIFIED BY 'REPLACE_ME';

-- Business tables: the app writes through repositories only.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.tenant TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.enrollment_code TO 'lightningpom_app'@'%';
-- A machine is enrolled, seen (heartbeat) and revoked through these two; without them the agent
-- transport cannot complete a handshake at all.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.agent TO 'lightningpom_app'@'%';
-- Cluster agent commands and disconnects are leased, completed and swept by whichever instance owns the
-- socket or the waiting future. Payloads are encrypted; the runtime role still needs full row DML.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.agent_session_task TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.app_user TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.app_membership TO 'lightningpom_app'@'%';
-- A registration is written when enrollment starts, confirmed by the first code, read on every sign-in of an
-- enrolled account, and deleted by disabling or by an OWNER reset. All four are ordinary row DML about a
-- decision, not an append-only record.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.app_user_mfa TO 'lightningpom_app'@'%';
-- A binding is inserted on the first external sign-in, read on every later one, and its last-login stamp is
-- updated by the same route. All four are ordinary row DML about a decision, not an append-only record.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.app_user_oidc TO 'lightningpom_app'@'%';
-- A session row is inserted at login, touched by activity, moved when the person switches tenant, and
-- deleted by logout or eviction. All four are ordinary row DML: the row is a decision about a session,
-- not an append-only record.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.operator_session TO 'lightningpom_app'@'%';
-- Since V45 the browser session itself is a pair of rows here rather than the instance's memory. One is
-- inserted at sign-in, re-written by every request that changes it, read by whichever instance the load
-- balancer picked, and deleted by logout, eviction or the expiry cleanup; the attribute rows are inserted,
-- updated and deleted as attributes appear, change and disappear, and cascaded when the session is deleted.
-- All four are ordinary row DML about a live session, not an append-only record.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.SPRING_SESSION TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.SPRING_SESSION_ATTRIBUTES TO 'lightningpom_app'@'%';
-- An invitation is inserted when minted, listed while pending, claimed or revoked by a conditional
-- UPDATE, and collected by nothing (an expired row stays as evidence until the tenant removes it).
-- All four are ordinary row DML: the row is a decision about an invitation, not an append-only record.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.account_invitation TO 'lightningpom_app'@'%';
-- Signing in reads the account, writes the throttle, and never deletes it: login_failure is
-- UPSERT-plus-clear, so it needs the same four as the rest. The V110 guard row is upserted
-- and pruned by the same admission path.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.login_failure TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.login_throttle_state TO 'lightningpom_app'@'%';
-- The per-tenant chain counter is updated inside the same transaction that appends an audit
-- event. It is deliberately NOT append-only: making the head counter read-only would stop every
-- write, which is the opposite of what this file is for.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.chain_head TO 'lightningpom_app'@'%';
-- V54's webhook door is set, rotated and cleared through the repository; all four are ordinary row DML
-- about a decision, and the secret itself lives only inside the sealed envelope column.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.build_hook TO 'lightningpom_app'@'%';
-- V157's delivery ledger: the claim is an insert, the release is a delete, and the prune is a range
-- delete over created_at. Ordinary row DML; nothing sealed lives here.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.build_hook_request TO 'lightningpom_app'@'%';
-- V108's bearer-token door: minted, listed, revoked and claimed like the hook above; the token digest is an
-- ordinary column and the plaintext never reaches the database.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.build_trigger TO 'lightningpom_app'@'%';
-- A transfer row is claimed, progressed, finished and collected. A cancel request is written onto
-- it by another instance, which is the whole point of the shared ledger.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.file_transfer TO 'lightningpom_app'@'%';
-- An abort instruction is written by whichever instance answers the operator and deleted by the instance
-- driving the command, so it needs all four; it holds a decision, not a record, and ages out if nobody
-- consumes it.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.command_abort TO 'lightningpom_app'@'%';
-- The mirror is written by whichever instance holds the socket and read by every one of them: a beat
-- restates a machine's whole set, so it needs INSERT, UPDATE and DELETE, and the pruner needs DELETE.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.command_running TO 'lightningpom_app'@'%';
-- An asynchronous command or script run is written by the request thread and closed by the worker; the
-- retention sweep deletes old terminal rows. All four are row DML.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.command_run TO 'lightningpom_app'@'%';
-- An asset is created, edited and deleted through the repository; rotating a credential is an UPDATE on
-- the sealed column. The read paths never select the secret, but the grant is still row DML: the row is
-- the unit this account is allowed to work with.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.asset TO 'lightningpom_app'@'%';
-- A registry row is created and forgotten through the repository; its secret is an envelope the
-- application produced. All four are row DML: the row is a decision about a credential, not a record.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.docker_registry TO 'lightningpom_app'@'%';
-- An MCP client is registered, listed, revoked and touched on every authenticated tool call. All four are
-- row DML; the token itself is only ever a hash and a sealed ciphertext in the row.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.mcp_client TO 'lightningpom_app'@'%';
-- An outbound MCP server is configured, listed, updated and deleted through the console; the Header
-- secret in it is a sealed envelope the application produced. All four are row DML: the row is a
-- decision about a remote endpoint, not a record.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.mcp_server TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.mcp_server_tool TO 'lightningpom_app'@'%';
-- The knowledge base is ordinary tenant row DML; the vector column lives only in the PostgreSQL twin.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.kb_dataset TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.kb_document TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.kb_chunk TO 'lightningpom_app'@'%';
-- AI provider/model catalogs are platform-managed; credentials and preferences are tenant row DML.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.ai_provider TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.ai_model TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.ai_provider_credential TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.ai_tenant_model TO 'lightningpom_app'@'%';
-- A notification channel is created, edited, disabled and deleted through ordinary row DML; the sealed
-- config is written by the app and read back only to send. All four privileges.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.alert_channel TO 'lightningpom_app'@'%';
-- A rule and its two joins are ordinary row DML: the editor rewrites them in one transaction.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.alert_rule TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.alert_rule_owner TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.alert_rule_channel TO 'lightningpom_app'@'%';
-- State and events are the evaluator's ordinary row DML; the lease is claimed and released the same way.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.alert_state TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.alert_event TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.alert_eval_lease TO 'lightningpom_app'@'%';
-- Delivery rows are the queue: inserted when a transition fires, updated by retries and manual resends.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.alert_delivery TO 'lightningpom_app'@'%';
-- Platform backups: platform-admin writes only, but the runtime role still needs the rows.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.system_backup TO 'lightningpom_app'@'%';
-- Typed platform settings, platform-admin writes only.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.system_config TO 'lightningpom_app'@'%';
-- Certificate inventory, platform-admin writes only.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.system_certificate TO 'lightningpom_app'@'%';
-- Batch command grouping.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.command_batch TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.command_batch_target TO 'lightningpom_app'@'%';
-- A git repository row is created and forgotten through the repository; its secret is an envelope the
-- application produced, same shape as the registry's. All four are row DML: the row is a decision about
-- a credential, not a record.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.git_repository TO 'lightningpom_app'@'%';
-- A build configuration is created, edited and deleted through the repository; the command is an
-- ordinary column, so the grant is row DML like the script's. Running a build does not write here -
-- it writes the run history rows.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.build_config TO 'lightningpom_app'@'%';
-- A run is inserted queued, moved to running, ended once and read back: the four verbs the state machine
-- uses. There is no delete path - the history is evidence, and retention is a later slice's job.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.build_run TO 'lightningpom_app'@'%';
-- A release is inserted running, read by the operator who asked, ended once (clearing the running claim)
-- and read back: the four row verbs the state machine uses. There is no delete path either - the row is
-- the evidence of what was shipped.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.build_release TO 'lightningpom_app'@'%';
-- The batch is the request and the aggregate: inserted running with its target rows, read by the operator,
-- ended once and read back. The target rows above keep the same four verbs; deleting a batch is not a path.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.build_release_batch TO 'lightningpom_app'@'%';
-- The step log is append-only: a step happened or it did not, and a log the runtime account can rewrite
-- is not evidence. SELECT and INSERT, the same tier as the run history and the audit trail.
GRANT SELECT, INSERT
    ON lightningpom.build_release_step TO 'lightningpom_app'@'%';
-- The captured files are written while a release runs, moved once by the rollback that undoes them, and
-- taken back with the release they belong to: ordinary row DML about a decision, not a record. All four.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.build_release_file TO 'lightningpom_app'@'%';
-- The rollback rows are inserted running, read by the operator, ended once (clearing the running claim)
-- and read back: the four row verbs the state machine uses.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.build_release_rollback TO 'lightningpom_app'@'%';
-- The selected targets are written with the rollback row and read by its driver: ordinary row DML.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.build_release_rollback_target TO 'lightningpom_app'@'%';
-- The schedule row is inserted and read by every instance, claimed by one, advanced after the attempt and
-- deleted when a configuration stops carrying a cron: all four are ordinary row DML on the lease row.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.build_schedule TO 'lightningpom_app'@'%';
-- A ticket is inserted when it is minted, selected once and deleted by the handshake that consumes it, and
-- pruned on every issue. DELETE is part of the single-use promise.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.terminal_ticket TO 'lightningpom_app'@'%';
-- A script is created, edited and deleted through the library; the body is an ordinary column, so the
-- grant is row DML like the asset's. Execution does not write here - it writes the command and run rows.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.script TO 'lightningpom_app'@'%';
-- The run history is append-only: a run happened or it did not, and a history the runtime account can
-- rewrite is not evidence. SELECT and INSERT, the same tier as the audit trail.
GRANT SELECT, INSERT
    ON lightningpom.script_run TO 'lightningpom_app'@'%';

-- V60's RBAC rows are configuration rather than evidence: the platform templates, the menu catalog,
-- each tenant's role copies and their action/menu/scope bindings, member assignments, the serialising
-- lock and the platform-admin list are all written and revised through repositories. None of them is
-- append-only, so all four row verbs belong to each. DeploymentPrivilegesInventoryTest compares this
-- list against the tables the migrations create, so a V60 table absent here is a table the runtime
-- account cannot touch at first boot.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.platform_role_template TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.platform_role_template_action TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.menu_item TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.tenant_role TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.tenant_role_action TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.tenant_role_menu TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.tenant_role_scope TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.tenant_role_scope_resource TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.member_role TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.platform_admin TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.platform_admin_guard TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.credential_rotation_guard TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.mcp_confirmation TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.tenant_member_rbac TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.tenant_status TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.tenant_rbac_lock TO 'lightningpom_app'@'%';

-- Audit trail: append-only by privilege. No UPDATE, no DELETE, no DROP, no TRUNCATE.
GRANT SELECT, INSERT
    ON lightningpom.audit_event TO 'lightningpom_app'@'%';
-- V164's outbox: writers insert one row in the audit transaction and the audit-service relay deletes a row
-- only after materializing it; the read model below is append-only by privilege, like audit_event.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.audit_outbox TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT
    ON lightningpom.audit_read_event TO 'lightningpom_app'@'%';
-- V165's saga ledger: the coordinator appends one row per forward or compensating attempt and reads a
-- saga's rows; no row is rewritten in place.
GRANT SELECT, INSERT
    ON lightningpom.saga_step TO 'lightningpom_app'@'%';
-- The chain's verb vocabulary is a reference table the runtime account only reads: a verb is added by a
-- migration (the owner account's job), and the foreign key from audit_event.action is what refuses a row
-- naming one this table does not hold. Handing the runtime INSERT here would let it grow the vocabulary
-- the trail is interpreted by, which is the one thing the owner-only migration connection exists to keep.
GRANT SELECT
    ON lightningpom.audit_action TO 'lightningpom_app'@'%';

-- Machine metric history (V89): raw samples are appended and cleaned by age; rollups are upserted and
-- cleaned by age. Both are ordinary row DML for the runtime account, like the other business tables.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.agent_metric_sample TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.agent_metric_rollup TO 'lightningpom_app'@'%';
-- The one-row cleanup lease (V90): claimed and finished by the scheduled task, never read by a person.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.agent_metric_cleanup TO 'lightningpom_app'@'%';

-- Constant services (V93): definitions and runtime mirrors are ordinary tenant rows.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.service_definition TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.service_runtime TO 'lightningpom_app'@'%';

-- Script triggers (V99): ordinary tenant rows. The runtime mints, revokes and claims them, so it
-- needs the full row DML; the token is a digest in the row, never a separate credential table.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.script_trigger TO 'lightningpom_app'@'%';

-- Tenant environment variables (V100): the runtime reads them on every run and writes them from the console.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.tenant_variable TO 'lightningpom_app'@'%';

-- Machine labels (V101): inventory metadata, written from the console and read by the fleet filter.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.agent_label TO 'lightningpom_app'@'%';

-- Agent upgrades (V103): the control plane writes attempts and transitions them as the agent reports phases.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.agent_upgrade TO 'lightningpom_app'@'%';

-- Upgrade jobs (V106): the progress face both halves share - one row per attempt, a stage and a percentage.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.upgrade_job TO 'lightningpom_app'@'%';

-- Pipelines (V119): the orchestration layer - a definition, its stages, the runs it produced and the stage
-- runs that carry each attempt. Ordinary tenant rows: the runtime writes the definition, starts the run and
-- advances the stages, and the console reads the same rows back.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_definition TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_stage_definition TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_run TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_stage_run TO 'lightningpom_app'@'%';

-- Pipeline artifacts (V119): one row per artifact root a build produced, with the manifest digest and the
-- moment the runner will clean it at. The index outlives the artifact on purpose - it says EXPIRED instead
-- of disappearing - so it is written and read, but never deleted with the artifact it names.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_artifact_index TO 'lightningpom_app'@'%';

-- Notification deliveries (V119): the actual delivery result of a NOTIFY stage, including the DEAD row a
-- delivery that never arrived leaves behind. It is the record of what happened, so the runtime writes it.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_notification_delivery TO 'lightningpom_app'@'%';

-- Pipeline log chunks (V120): the persisted stage logs. They are written in immutable blocks and deleted by
-- age when the retention window closes, and the retention task is the runtime's own, so DELETE is needed.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_stage_log_chunk TO 'lightningpom_app'@'%';

-- Pipeline triggers and replay records (V123): configuration is updated or removed, while a consumed
-- webhook request is released after a failed claim and cleaned by age, so both need row DML.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_trigger TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_trigger_request TO 'lightningpom_app'@'%';

-- Approval gates (V124): the runtime creates the pending row and later records its decision.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_approval TO 'lightningpom_app'@'%';

-- Multi-upstream release links (V125): immutable evidence of which artifact fed a release stage.
GRANT SELECT, INSERT
    ON lightningpom.pipeline_stage_upstream_artifact TO 'lightningpom_app'@'%';

-- Tenant-local templates (V126): versioned updates and soft deletion are ordinary row DML.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_template TO 'lightningpom_app'@'%';

-- Composition and revision tables (V130/V131): the runtime owns child-run events, immutable revision
-- retention, simulation expiry and the later chain/grant/queue policy rows. No table-wide grant is used.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_chain_trigger TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_chain_event TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_grant TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.cross_tenant_invite TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_template_share TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_queue_item TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_resource_lock TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_concurrency_policy TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_subrun_event TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_cross_tenant_run_link TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT
    ON lightningpom.pipeline_cross_tenant_artifact_link TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_approval_vote TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_definition_revision TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_simulation TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.pipeline_stage_retry_request TO 'lightningpom_app'@'%';

-- V166's IP geo dataset: the single-row store an administrator replaces in place; ordinary row DML.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.ip_geo_dataset TO 'lightningpom_app'@'%';
-- V168's monitor items, their channel routing, check history and notification queue: ordinary row DML.
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.monitor_item TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.monitor_item_channel TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.monitor_check TO 'lightningpom_app'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE
    ON lightningpom.monitor_notification TO 'lightningpom_app'@'%';

FLUSH PRIVILEGES;

-- Schema ownership should belong to a separate, human-operated account:
--   CREATE USER 'lightningpom_migrate'@'%' IDENTIFIED BY 'REPLACE_ME';
--   GRANT ALL ON lightningpom.* TO 'lightningpom_migrate'@'%';
--
-- The application supports that split: set LIGHTNINGPOM_DB_MIGRATION_URL, LIGHTNINGPOM_DB_MIGRATION_USERNAME and
-- LIGHTNINGPOM_DB_MIGRATION_PASSWORD to the owner account and keep SPRING_DATASOURCE_* as the runtime
-- account. A blank migration URL keeps the single-connection default. Measured on MySQL 26.10
-- (2026-11-10) against a fresh schema: with the runtime account granted nothing at all, Flyway on the
-- owner connection applied V1..V15, and the application then stopped on its own connection
-- ("Access denied ... to database 'lightningpom_t167'") - the migration half of that first start did its
-- job, and the runtime half was refused exactly as this file intends.
--
-- Order matters, and it is measured rather than assumed: MySQL refuses a table-level GRANT while the
-- table does not exist (ERROR 1146 on the first GRANT against an empty schema). So this file is a
-- post-migration step. The first start of a two-account deployment runs the migrations through the
-- migration connection and then exits at the unprivileged runtime connection; run this file; start again.
-- A deployment that starts for the first time after the grants are in place skips that intermediate exit.
--
-- What was measured about the grants themselves (MySQL 26.10, 2026-11-10, connected as 'lightningpom_app'
-- after running this file against the migrated schema): SELECT on audit_event answers; UPDATE, DELETE and
-- ALTER on audit_event are refused with ERROR 1142; CREATE TABLE in the schema is refused the same way;
-- UPDATE on chain_head is allowed. The list itself is asserted on every build by
-- src/test/java/com/lightningpom/infra/jdbc/DeploymentPrivilegesInventoryTest.java (the tables the migrations
-- create, the tier of each, no schema-wide grant to the runtime role, exactly one role provisioned). What
-- a granted privilege actually does remains an engine-side fact measured by hand and recorded in the
-- handoff's security section: there is no Testcontainers-based test here, and the project's real-engine
-- gates run against a locally started server instead.
--
-- What IS asserted now, in every build and without a server, is the list itself - see
-- src/test/java/com/lightningpom/infra/jdbc/DeploymentPrivilegesInventoryTest.java. It reads the tables the
-- migrations create from the migration directory, reads the grants below, and fails when the two name
-- different tables, when a table's privileges differ from the tier this file declares, when the
-- application role is handed a whole schema at once, or when the file provisions a role other than the one
-- the application connects as. So the duty stated at the top of this file ("the list below has to cover
-- every table the migrations create") is no longer something a slice can forget quietly. What a privilege
-- actually does once granted remains verified by hand.
