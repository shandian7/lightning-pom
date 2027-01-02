/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.platform.infra.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The upgrade path for the audit chain's head row, run against whichever engine calls it.
 *
 * <p>{@code chain_head} is new, so a real install arrives with chains and no heads. If the migration
 * adopts the wrong head — or none — the next append starts a second history from sequence 1 and nothing
 * downstream complains loudly about it. Both dialects carry their own copy of that migration, so both run
 * this: the standalone delivery is the one whose databases actually already have rows.
 */
public final class ChainHeadBackfillScenario {

    private static final Instant AT = Instant.parse("2026-11-02T10:00:00Z");

    private static final String INSERT_EVENT =
            "INSERT INTO audit_event (tenant_id, seq, event_id, actor, action, target, detail,"
                    + " occurred_at_epoch_millis, prev_hash, hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private ChainHeadBackfillScenario() {}

    public static void assertAdoptsTheExistingHead(JdbcTemplate jdbc, DataSource dataSource, DatabaseVendor vendor) {
        TenantId tenant = new TenantId(UUID.randomUUID());
        // Real actions rather than "first"/"second": since V43 the engine refuses a verb outside the
        // vocabulary through the audit_action reference table, so a scenario that seeded invented actions
        // would fail the very constraint it now lives under.
        List<AuditEvent> seeded = List.of(
                AuditEvent.of(tenant, "operator", "identity.login", "target", "one", AT),
                AuditEvent.of(tenant, "operator", "identity.user.create", "target", "two", AT.plusSeconds(1)),
                AuditEvent.of(tenant, "operator", "identity.password.change", "target", "three", AT.plusSeconds(2)));

        String previous = AuditChain.GENESIS;
        String lastHash = previous;
        for (int index = 0; index < seeded.size(); index++) {
            AuditEvent event = seeded.get(index);
            long seq = index + 1;
            lastHash = AuditChain.hashOf(seq, event, previous);
            jdbc.update(
                    INSERT_EVENT,
                    tenant.toString(),
                    seq,
                    event.id().toString(),
                    event.actor(),
                    event.action(),
                    event.target(),
                    event.detail(),
                    event.occurredAt().toEpochMilli(),
                    previous,
                    lastHash);
            previous = lastHash;
        }

        // The state an upgrade sees: rows already there and no head table at all, so V5 is pending rather
        // than replayed — a replayed versioned migration trips over its own CREATE TABLE.
        //
        // Everything from V5 onwards is rolled back together. Deleting only the head's own row would leave
        // a newer migration applied *behind* a deleted older one, and Flyway refuses to validate a history
        // with a hole in it — a failure that says nothing about the backfill being measured here. Adding V7
        // means adding it to this list and to the drops; forgetting turns into a loud validation error, not
        // a silent pass.
        // V12 creates its own table, so the drop above cannot undo it: without this line the re-run
        // finds a command_abort that its own history says was never applied.
        jdbc.execute("DROP TABLE IF EXISTS command_abort");
        // V65 creates the asynchronous command/script run table; its history row goes with the others below.
        jdbc.execute("DROP TABLE IF EXISTS command_run");
        // V13 creates its own table too; the same rule as above, and the same loud validation failure if
        // it is missed.
        jdbc.execute("DROP TABLE IF EXISTS command_running");
        // V14 creates the asset table; V15 creates the ticket table. Their history rows go with the others below.
        // V159 makes the ticket a child of the asset, so the ticket goes first: MySQL refuses to drop a parent
        // a foreign key still names (error 3730), whether or not the child holds a row.
        jdbc.execute("DROP TABLE IF EXISTS terminal_ticket");
        jdbc.execute("DROP TABLE IF EXISTS asset");
        // V29 creates the session registry; its history row goes with the others below.
        jdbc.execute("DROP TABLE IF EXISTS operator_session");
        // V30 creates the MFA registration table; V31 only re-constrains audit_event, which stays.
        jdbc.execute("DROP TABLE IF EXISTS app_user_mfa");
        // V32 creates the OIDC binding table; V33 re-constrains audit_event again.
        jdbc.execute("DROP TABLE IF EXISTS app_user_oidc");
        // V34 creates the invitation table; V35 re-constrains audit_event once more.
        jdbc.execute("DROP TABLE IF EXISTS account_invitation");
        // V37 creates the registry table; its history row goes with the others below.
        jdbc.execute("DROP TABLE IF EXISTS docker_registry");
        jdbc.execute("DROP TABLE IF EXISTS mcp_client");
        jdbc.execute("DROP TABLE IF EXISTS kb_dataset");
        jdbc.execute("DROP TABLE IF EXISTS kb_chunk");
        jdbc.execute("DROP TABLE IF EXISTS kb_document");
        // V75 creates the delivery queue; V74's children go before the rule they name. V70's channel is
        // named by alert_rule_channel, so the channel goes LAST: dropping it first fails on MySQL with
        // error 3730 (a foreign key still names it) and leaves the scenario half-dismantled for every
        // test that runs afterwards.
        jdbc.execute("DROP TABLE IF EXISTS alert_delivery");
        jdbc.execute("DROP TABLE IF EXISTS alert_event");
        jdbc.execute("DROP TABLE IF EXISTS alert_state");
        jdbc.execute("DROP TABLE IF EXISTS alert_eval_lease");
        // V72 creates the rule and its two joins; the children go before the parent.
        jdbc.execute("DROP TABLE IF EXISTS alert_rule_channel");
        jdbc.execute("DROP TABLE IF EXISTS alert_rule_owner");
        jdbc.execute("DROP TABLE IF EXISTS alert_rule");
        // V168's monitor tables name alert_channel through monitor_item_channel, so the children go before the
        // channel below; V166's geo dataset has no parent and simply goes with them.
        jdbc.execute("DROP TABLE IF EXISTS monitor_notification");
        jdbc.execute("DROP TABLE IF EXISTS monitor_check");
        jdbc.execute("DROP TABLE IF EXISTS monitor_item_channel");
        jdbc.execute("DROP TABLE IF EXISTS monitor_item");
        jdbc.execute("DROP TABLE IF EXISTS ip_geo_dataset");
        // V70 creates the channel table; the rule join above was the only thing still naming it.
        jdbc.execute("DROP TABLE IF EXISTS alert_channel");
        // V54 creates the hook table and, on SQLite, triggers that read build_config. Both the table and
        // its triggers go before the configuration: the MySQL foreign key would refuse the parent drop,
        // and SQLite re-parses every trigger program on the ALTER TABLE below, so one pointing at a
        // dropped table fails that DDL rather than the migration being measured (V51 recorded the same
        // shape for build_run).
        if (vendor == DatabaseVendor.SQLITE) {
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_hook_config_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_hook_config_update");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_config_hook_delete");
        }
        // V157 adds the delivery ledger as a child of build_hook, so it goes first: MySQL refuses to drop
        // a parent a foreign key still names.
        jdbc.execute("DROP TABLE IF EXISTS build_hook_request");
        jdbc.execute("DROP TABLE IF EXISTS build_hook");
        // V57 creates the release table, whose key names the run, and installs a trigger on build_run that
        // reads it. V58 adds the batch table and its own triggers, one of which reads build_run. V59 adds the
        // step log, whose declared keys name the batch and the target. The triggers go first: SQLite re-parses
        // every trigger program on a later schema change, and one pointing at a dropped table fails that DDL
        // rather than the migration being measured. Then the step log, the child table, the batch, the run.
        if (vendor == DatabaseVendor.SQLITE) {
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_run_release_delete");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_batch_run_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_batch_run_update");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_run_release_batch_delete");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_batch_delete");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_step_batch_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_step_target_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_batch_step_delete");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_step_target_delete");
            // V88 adds two tables under the release, and the six triggers that hold their references.
            // They go before the tables they read, for the same reason as the four above: SQLite
            // re-parses every trigger program when a later ALTER TABLE rewrites a table's schema, so a
            // trigger pointing at a dropped table fails that DDL rather than the migration being measured.
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_file_batch_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_file_target_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_rollback_batch_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_file_batch_delete");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_rollback_batch_delete");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_release_file_target_delete");
        }
        // V60 adds the eleven RBAC tables and, on SQLite, the triggers that stand in for their foreign
        // keys. They are children of nothing this scenario keeps, so the whole version comes off: the
        // triggers first (SQLite re-parses every trigger program on the later app_user ALTER), then the
        // child rows, then the roles and templates a RESTRICT key would otherwise refuse to drop on MySQL.
        if (vendor == DatabaseVendor.SQLITE) {
            jdbc.execute("DROP TRIGGER IF EXISTS trg_rbac_template_action_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_rbac_role_action_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_rbac_role_menu_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_rbac_role_scope_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_rbac_scope_resource_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_rbac_member_role_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_rbac_role_delete");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_rbac_menu_delete");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_rbac_template_delete");
        }
        jdbc.execute("DROP TABLE IF EXISTS tenant_role_scope_resource");
        jdbc.execute("DROP TABLE IF EXISTS tenant_role_scope");
        jdbc.execute("DROP TABLE IF EXISTS tenant_role_action");
        jdbc.execute("DROP TABLE IF EXISTS tenant_role_menu");
        jdbc.execute("DROP TABLE IF EXISTS member_role");
        jdbc.execute("DROP TABLE IF EXISTS tenant_role");
        jdbc.execute("DROP TABLE IF EXISTS platform_role_template_action");
        jdbc.execute("DROP TABLE IF EXISTS platform_role_template");
        jdbc.execute("DROP TABLE IF EXISTS menu_item");
        jdbc.execute("DROP TABLE IF EXISTS platform_admin");
        jdbc.execute("DROP TABLE IF EXISTS platform_admin_guard");
        jdbc.execute("DROP TABLE IF EXISTS tenant_member_rbac");
        jdbc.execute("DROP TABLE IF EXISTS tenant_status");
        jdbc.execute("DROP TABLE IF EXISTS tenant_rbac_lock");
        jdbc.execute("DROP TABLE IF EXISTS build_release_step");
        // V88's two tables are children of the release tables, so they go first: MySQL refuses to drop a
        // parent a foreign key still names (error 3730), whether or not the child holds a row.
        jdbc.execute("DROP TABLE IF EXISTS build_release_file");
        jdbc.execute("DROP TABLE IF EXISTS build_release_rollback_target");
        jdbc.execute("DROP TABLE IF EXISTS build_release_rollback");
        jdbc.execute("DROP TABLE IF EXISTS build_release");
        jdbc.execute("DROP TABLE IF EXISTS build_release_batch");
        // V51 creates the run table and its triggers name the configuration table, so the run goes next:
        // dropping the parent while a trigger still points at it leaves SQLite failing every later frame
        // with "no such table" rather than a clear message.
        jdbc.execute("DROP TABLE IF EXISTS build_run");
        // V55 adds the schedule lease and, on SQLite, a trigger that reads build_config; drop the trigger
        // before the parent so the later app_user ALTER does not re-parse a program whose table is gone.
        if (vendor == DatabaseVendor.SQLITE) {
            jdbc.execute("DROP TRIGGER IF EXISTS trg_build_schedule_config_insert");
        }
        jdbc.execute("DROP TABLE IF EXISTS build_schedule");
        // V160 makes V108's trigger table a child of build_config, so it goes before its parent: MySQL
        // refuses to drop a parent a foreign key still names (error 3730).
        jdbc.execute("DROP TABLE IF EXISTS build_trigger");
        // V49 creates the build configuration table; the same rule as above.
        jdbc.execute("DROP TABLE IF EXISTS build_config");
        // V47 creates the repository table, and it has to go AFTER build_config: V50's
        // fk_build_config_repository makes build_config the child, and MySQL refuses to drop a parent a
        // foreign key still names (error 3730). Dropping it up with the other V4x tables aborted this
        // rebuild mid-way and left operator_session missing for every test that ran afterwards.
        jdbc.execute("DROP TABLE IF EXISTS git_repository");
        jdbc.execute("DROP TABLE IF EXISTS script_run");
        jdbc.execute("DROP TABLE IF EXISTS script");
        jdbc.execute("DROP TABLE IF EXISTS file_transfer");
        jdbc.execute("DROP TABLE IF EXISTS system_backup");
        jdbc.execute("DROP TABLE IF EXISTS system_config");
        jdbc.execute("DROP TABLE IF EXISTS command_batch_target");
        jdbc.execute("DROP TABLE IF EXISTS command_batch");
        jdbc.execute("DROP TABLE IF EXISTS system_certificate");
        // V89 creates the metric history tables; they name no parent this scenario keeps, so they simply go.
        jdbc.execute("DROP TABLE IF EXISTS agent_metric_sample");
        jdbc.execute("DROP TABLE IF EXISTS agent_metric_rollup");
        jdbc.execute("DROP TABLE IF EXISTS agent_metric_cleanup");
        jdbc.execute("DROP TABLE IF EXISTS agent_upgrade");
        jdbc.execute("DROP TABLE IF EXISTS agent_label");
        jdbc.execute("DROP TABLE IF EXISTS service_runtime");
        jdbc.execute("DROP TABLE IF EXISTS service_definition");
        // V99 creates the public trigger table; it names no parent this scenario keeps, so it simply goes.
        jdbc.execute("DROP TABLE IF EXISTS script_trigger");
        // V100 creates the tenant variable table; same shape, no parent to keep.
        jdbc.execute("DROP TABLE IF EXISTS tenant_variable");
        // V119 and V120 create seven pipeline tables. They are not children of anything this scenario keeps,
        // so they come off whole - but in dependency order: the log chunks, artifact rows and delivery rows
        // name a stage run, which names both a run and a stage definition. V118 only seeds rows into RBAC
        // tables that the block above already drops, so it needs no drops of its own; its menu and grant rows
        // are re-created when the replay reaches V60.
        // V123-V126 add the phase-two trigger, approval, upstream-link and template tables. Their
        // children go before the pipeline definition they name, and V125's altered stage column is
        // recreated with pipeline_stage_run below.
        if (vendor == DatabaseVendor.MYSQL) {
            jdbc.execute("ALTER TABLE pipeline_run DROP FOREIGN KEY fk_pipeline_run_parent_stage");
            jdbc.execute("ALTER TABLE pipeline_run DROP FOREIGN KEY fk_pipeline_run_parent");
            jdbc.execute("ALTER TABLE pipeline_run DROP FOREIGN KEY fk_pipeline_run_root");
            jdbc.execute("ALTER TABLE pipeline_stage_run DROP FOREIGN KEY fk_pipeline_stage_parent");
            jdbc.execute("ALTER TABLE pipeline_stage_run DROP FOREIGN KEY fk_pipeline_stage_aggregate");
        }
        jdbc.execute("DROP TABLE IF EXISTS pipeline_approval_vote");
        // V142 adds the cross-tenant run/artifact references; the child reference goes before its run link.
        jdbc.execute("DROP TABLE IF EXISTS pipeline_cross_tenant_artifact_link");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_cross_tenant_run_link");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_subrun_event");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_chain_event");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_chain_trigger");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_grant");
        // V153's invite table survives the rollback otherwise, and the replay meets its own CREATE.
        jdbc.execute("DROP TABLE IF EXISTS cross_tenant_invite");
        // V154's AI tables have foreign keys from tenant rows to the global catalog, so children first.
        jdbc.execute("DROP TABLE IF EXISTS ai_tenant_model");
        jdbc.execute("DROP TABLE IF EXISTS ai_provider_credential");
        jdbc.execute("DROP TABLE IF EXISTS ai_model");
        jdbc.execute("DROP TABLE IF EXISTS ai_provider");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_template_share");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_queue_item");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_resource_lock");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_concurrency_policy");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_definition_revision");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_simulation");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_stage_retry_request");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_stage_upstream_artifact");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_approval");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_trigger_request");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_trigger");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_template");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_stage_log_chunk");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_artifact_index");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_notification_delivery");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_stage_run");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_run");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_stage_definition");
        jdbc.execute("DROP TABLE IF EXISTS pipeline_definition");
        jdbc.execute("DROP TABLE chain_head");
        // V45 adds the shared session store. Its two tables are dropped whole, and on SQLite the AFTER DELETE
        // trigger that replaces the unenforced foreign key goes first so the replay's CREATE TRIGGER has a clean
        // schema to land on; the parent drop would take the trigger anyway, but the explicit order does not rely
        // on that.
        if (vendor == DatabaseVendor.SQLITE) {
            jdbc.execute("DROP TRIGGER IF EXISTS trg_spring_session_attributes_delete");
        }
        jdbc.execute("DROP TABLE IF EXISTS SPRING_SESSION_ATTRIBUTES");
        jdbc.execute("DROP TABLE IF EXISTS SPRING_SESSION");
        // V106 creates the upgrade job table; its history row goes with the others below.
        jdbc.execute("DROP TABLE IF EXISTS upgrade_job");
        // V108 created the bearer-token trigger table; it is dropped above, before build_config, because
        // V160 made it that table's child. Its history row goes with the others below.
        // V110 creates the throttle guard table; the chain-adoption replay does not need it.
        jdbc.execute("DROP TABLE IF EXISTS login_throttle_state");
        // V116 is the cluster agent-task queue; it has no parent this replay keeps.
        jdbc.execute("DROP TABLE IF EXISTS agent_session_task");
        // V8 and V41 are indexes, not tables, so the drops above cannot undo them: leaving one in place makes
        // the re-run fail on "index already exists" -- an error about the scenario, not about the migration.
        // Their history rows are removed by the DELETE below, and the drop statement differs per engine, which
        // is the one place this shared scenario has to say so.
        if (vendor == DatabaseVendor.MYSQL) {
            jdbc.execute("ALTER TABLE enrollment_code DROP INDEX ux_enrollment_code_digest");
            jdbc.execute("ALTER TABLE login_failure DROP INDEX idx_login_failure_at");
            jdbc.execute("ALTER TABLE tenant DROP INDEX uq_tenant_display_name");
        } else {
            jdbc.execute("DROP INDEX ux_enrollment_code_digest");
            jdbc.execute("DROP INDEX idx_login_failure_at");
            jdbc.execute("DROP INDEX uq_tenant_display_name");
        }
        // V44 points four identity tables at app_user and, on SQLite, installs the BEFORE INSERT/UPDATE
        // triggers that hold on a connection which never enabled the pragma. Three of those tables are dropped
        // whole above, so their triggers leave with them; app_membership stays. Its triggers read app_user,
        // and SQLite re-parses every trigger program when an ALTER TABLE rewrites a table's schema, so the
        // two come off before the column drop below rather than being carried into it. The MySQL keys are
        // dropped where V43's is: one of the four sits on a table this scenario keeps.
        if (vendor == DatabaseVendor.SQLITE) {
            jdbc.execute("DROP TRIGGER IF EXISTS trg_app_membership_user_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_app_membership_user_update");
        }
        // V9 adds a column to a table this scenario leaves in place, so the rollback has to remove the column
        // as well as the history row — otherwise the re-run reports "duplicate column name", which is a complaint
        // about this scenario rather than about the migration. Same statement on both engines.
        jdbc.execute("ALTER TABLE app_user DROP COLUMN password_change_required");
        // V10 needs no drop of its own: it alters file_transfer, which is deleted whole above. Its history row
        // still has to go, and that is the only line a new migration has to touch when its table is dropped.
        // V11 is the same case with a twist: it re-creates file_transfer under a temporary name and renames,
        // so the drop above already leaves the right final state - but its history row has to go as well, or
        // the re-run sees an applied V11 behind a deleted V6 and refuses to validate.
        //
        // V16 alters audit_event, which this scenario deliberately leaves in place (it carries the chain being
        // adopted). Its history row has to go so the re-run can reach it; the CHECK V16 added is no longer on
        // the live table by the time this runs - V43 removed it - so there is nothing to drop for that version.
        //
        // V43 is the version that does leave objects behind: audit_action itself, the foreign key from
        // audit_event.action and - on SQLite - the triggers that enforce the same rule without the pragma. The
        // replay would stop on "table audit_action already exists", and the parent cannot be dropped while the
        // child still points at it and holds the chain being adopted. MySQL names the constraint to drop;
        // SQLite's inline foreign key has no name to drop, so the pragma that would enforce it is switched off
        // for the replay instead (a connection that never enabled it is unaffected) and put back afterwards.
        // The triggers have to go before the table they read: SQLite re-parses every trigger program when a
        // later ALTER TABLE rewrites the schema, so a trigger pointing at a dropped table fails the next DDL
        // (measured here - the agent column drop below is the statement that reports it).
        boolean restoreForeignKeys = false;
        if (vendor == DatabaseVendor.MYSQL) {
            jdbc.execute("ALTER TABLE audit_event DROP FOREIGN KEY fk_audit_event_action");
            jdbc.execute("DROP TABLE IF EXISTS audit_action");
            // V44's other three keys ride on tables dropped whole above; this one sits on app_membership, which
            // this scenario keeps, and the replay would stop on a duplicate constraint name without this line.
            jdbc.execute("ALTER TABLE app_membership DROP FOREIGN KEY fk_app_membership_user");
        } else {
            jdbc.execute("DROP TRIGGER IF EXISTS trg_audit_event_action_insert");
            jdbc.execute("DROP TRIGGER IF EXISTS trg_audit_event_action_update");
            restoreForeignKeys = foreignKeysEnabled(jdbc);
            jdbc.execute("PRAGMA foreign_keys = OFF");
            jdbc.execute("DROP TABLE IF EXISTS audit_action");
        }
        // V48 adds agent.kind under a CHECK, and agent is a table this scenario leaves in place. MySQL drops
        // the column (and the constraint that names only it) in one statement; SQLite refuses DROP COLUMN for
        // a column a CHECK names, so the way back there is the same rebuild V48 itself used, minus that column
        // and its constraint. Without this the replay dies on "Duplicate column name 'kind'" - a complaint
        // about this scenario, not about the migration.
        if (vendor == DatabaseVendor.SQLITE) {
            jdbc.execute("ALTER TABLE agent RENAME TO agent_post_v48");
            jdbc.execute("CREATE TABLE agent ("
                    + "tenant_id VARCHAR(36) NOT NULL, "
                    + "id VARCHAR(36) NOT NULL, "
                    + "name VARCHAR(64) NOT NULL, "
                    + "public_key VARCHAR(256) NOT NULL, "
                    + "agent_version VARCHAR(32) NOT NULL, "
                    + "enrolled_at_epoch_millis BIGINT NOT NULL, "
                    + "last_seen_at_epoch_millis BIGINT NOT NULL, "
                    + "revoked_at_epoch_millis BIGINT, "
                    + "running_commands_advertised INTEGER NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (tenant_id, id))");
            jdbc.execute("INSERT INTO agent (tenant_id, id, name, public_key, agent_version,"
                    + " enrolled_at_epoch_millis, last_seen_at_epoch_millis, revoked_at_epoch_millis,"
                    + " running_commands_advertised) "
                    + "SELECT tenant_id, id, name, public_key, agent_version, enrolled_at_epoch_millis,"
                    + " last_seen_at_epoch_millis, revoked_at_epoch_millis, running_commands_advertised "
                    + "FROM agent_post_v48");
            jdbc.execute("DROP TABLE agent_post_v48");
            jdbc.execute("CREATE UNIQUE INDEX uq_agent_name ON agent (tenant_id, name)");
            jdbc.execute("CREATE UNIQUE INDEX uq_agent_public_key ON agent (public_key)");
        } else {
            jdbc.execute("ALTER TABLE agent DROP INDEX uq_agent_active_public_key");
            jdbc.execute("ALTER TABLE agent DROP INDEX uq_agent_active_name");
            jdbc.execute("ALTER TABLE agent DROP INDEX idx_agent_session_owner");
            jdbc.execute("ALTER TABLE agent DROP CHECK ck_agent_session_state");
            jdbc.execute("ALTER TABLE agent DROP COLUMN active_public_key");
            jdbc.execute("ALTER TABLE agent DROP COLUMN active_name");
            jdbc.execute("ALTER TABLE agent DROP COLUMN active_session_id");
            jdbc.execute("ALTER TABLE agent DROP COLUMN active_session_owner_instance_id");
            jdbc.execute("ALTER TABLE agent DROP COLUMN active_session_generation");
            jdbc.execute("ALTER TABLE agent DROP COLUMN active_session_state");
            jdbc.execute("ALTER TABLE agent DROP COLUMN active_session_lease_until_epoch_millis");
            jdbc.execute("ALTER TABLE agent DROP COLUMN revocation_epoch");
            jdbc.execute("ALTER TABLE agent DROP COLUMN kind");
            // V2 created these two indexes and V114 drops them on its way to the active-only pair. V2 is not
            // replayed (the DELETE below starts at V5), and the head database this scenario starts from has
            // already had V114 applied, so both are gone by now. SQLite rebuilds the whole table above and
            // re-creates them there; MySQL drops in place and has to restore them the same way, or replaying
            // V114 fails with "Can't DROP 'uq_agent_public_key'; check that column/key exists" (error 1091).
            jdbc.execute("CREATE UNIQUE INDEX uq_agent_name ON agent (tenant_id, name)");
            jdbc.execute("CREATE UNIQUE INDEX uq_agent_public_key ON agent (public_key)");
        }
        // V17 adds a column to agent, which this scenario also leaves in place, so the column comes off for
        // the same reason app_user's does: a re-run would otherwise complain about a duplicate column, which
        // is a complaint about this scenario rather than about the migration.
        jdbc.execute("ALTER TABLE agent DROP COLUMN running_commands_advertised");
        // V26, V28, V31 and V33 rebuild (or re-constrain) audit_event and leave no separate table or index
        // behind, so their history rows have to go or the re-run sees an applied version behind the deleted ones.
        // V29's table is dropped above and its history row goes with the same DELETE; V32's row goes with it too.
        // V39 rebuilds audit_event one more time (the unbind verb), and V40 adds a column to terminal_ticket,
        // which is dropped above, so neither needs a drop of its own - only its history row here. V41 is an
        // index over login_failure, a table this scenario leaves in place: its object is dropped with V8's
        // above, for the same "index already exists" reason. V42 adds a revision column to asset and script,
        // both of which are dropped whole above, so replay re-creates the tables and then the column - its
        // history row is the only rollback it needs. V43 leaves audit_action and the foreign key, both rolled
        // back above; V16-V39 only re-constrain audit_event, so the replay reaches them on the table in place.
        // V44 is the same shape as V43 spread over four tables: the three it rebuilds that this scenario drops
        // are re-created by their own versions before the replay reaches them, and the one table it rebuilds
        // that stays here (app_membership) loses its triggers and its MySQL key above, so the replay can build
        // the same four tables again.
        //
        // V45 is two new tables and no re-declaration: both are dropped whole near the top (after the SQLite
        // trigger that lives on the parent), so its history row is the only thing the replay has to clear.
        // V46 only appends a verb to audit_action, which V43 re-creates before the replay reaches it, so its
        // history row is the only rollback it needs as well.
        // V47, V49, V50 and V51 belong to tables this scenario drops whole (git_repository, build_config,
        // build_run), so like V45 their history row is the only rollback each needs. V53 and V56 only add
        // columns to build_config/build_run, both dropped above; V54's hook table, V55's lease table,
        // V57's release table, V58's batch table and V59's step log are dropped above too. V60's eleven RBAC
        // tables are dropped above with their SQLite triggers, and only adds verbs to audit_action, which V43
        // rebuilds before the replay reaches it. The history row is the whole rollback for each.
        // V84 creates command_batch, which is dropped whole above; V85 only adds a column to it, so its
        // history row joins the same DELETE. Forgetting a version here is the loud validation failure the
        // V87 widens the two release status CHECKs and adds the batch cancel flag; both release tables are
        // dropped whole above, so its history row joins the same DELETE. Forgetting a version here is the
        // loud validation failure the comment above V12 describes, not a silent pass.
        // V153 creates the cross-tenant invite table, which this scenario leaves standing; like every
        // other version above it, its history row is the whole rollback.
        // V155 creates the credential rotation guard, which also stays standing as a table: dropping it
        // keeps the replay from meeting its own CREATE TABLE, and its history row joins the same DELETE
        // so the replayed chain reaches it once.
        // V164 creates the audit outbox and read model; audit_event stays in place with the chain being
        // adopted, so the two newer tables have to come off before the replay reaches their CREATEs.
        jdbc.execute("DROP TABLE IF EXISTS audit_outbox");
        jdbc.execute("DROP TABLE IF EXISTS audit_read_event");
        // V165 creates the cross-service saga ledger; it has no parent this scenario keeps.
        jdbc.execute("DROP TABLE IF EXISTS saga_step");
        jdbc.execute("DROP TABLE IF EXISTS credential_rotation_guard");
        // V156 creates the MCP confirmation memory, which also stands as a table; same rule as above.
        jdbc.execute("DROP TABLE IF EXISTS mcp_confirmation");
        // V161 creates the outbound MCP server tables; the child goes first because the tool catalogue
        // is a foreign-key child of the server row. Same rule as above.
        jdbc.execute("DROP TABLE IF EXISTS mcp_server_tool");
        jdbc.execute("DROP TABLE IF EXISTS mcp_server");
        // V163 adds the service column to audit_event and chain_head (both kept here with the chain being
        // adopted). Its history row must go with the rest so the replay is monotonic; the replayed V163
        // rebuilds both tables and copies the seeded rows under the legacy 'control-plane' marker.
        // V158 rebuilds agent_session_task (already dropped above) and V159 rebuilds terminal_ticket and
        // installs triggers on it and on asset (both tables dropped above, so the triggers go with them);
        // their history rows join the same DELETE like every version above.
        // V151 adds a column to tenant, which survives the rollback - without this the replay meets its own
        // column and dies on "duplicate column name". V152 needs no line: tenant_member_rbac is dropped whole
        // above and comes back from the replay carrying its column.
        jdbc.execute("ALTER TABLE tenant DROP COLUMN visibility");
        // V163 added the service column to audit_event (the one kept table V5 does not drop and rebuild)
        // and re-keyed it on (service, tenant_id, seq); the replay must meet V163 on the pre-split shape.
        // SQLite V163 rebuilds audit_event instead of ALTER ADD COLUMN, so its replay tolerates the
        // column and needs no reversal.
        if (vendor == DatabaseVendor.MYSQL) {
            jdbc.execute("ALTER TABLE audit_event DROP PRIMARY KEY, ADD PRIMARY KEY (tenant_id, seq)");
            jdbc.execute("ALTER TABLE audit_event DROP COLUMN service");
        } else if (vendor == DatabaseVendor.POSTGRESQL) {
            jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT audit_event_pkey");
            jdbc.execute("ALTER TABLE audit_event ADD PRIMARY KEY (tenant_id, seq)");
            jdbc.execute("ALTER TABLE audit_event DROP COLUMN service");
        }
        jdbc.update(
                "DELETE FROM flyway_schema_history WHERE version IN ('5', '6', '7', '8', '9', '10', '11', '12', '13',"
                        + " '14', '15', '16', '17', '18', '19', '20', '21', '22', '23', '24', '25', '26', '27', '28',"
                        + " '29', '30', '31', '32', '33', '34', '35', '36', '37', '38', '39', '40', '41', '42', '43',"
                        + " '44', '45', '46', '47', '48', '49', '50', '51', '52', '53', '54', '55', '56', '57', '58',"
                        + " '59', '60', '61', '62', '63', '64', '65', '66', '67', '68', '69', '70', '71', '72', '73', '74', '75', '76', '77', '78', '79', '80', '81', '82', '83', '84', '85', '86', '87', '88', '89', '90', '91', '92', '93', '94', '95', '96', '97', '98', '99', '100', '101', '102', '103', '104', '105', '106', '107', '108', '109', '110', '111', '112', '113', '114', '115', '116', '117', '118', '119', '120', '121', '122', '123', '124', '125', '126', '127', '128', '129', '130', '131', '132', '133', '134', '135', '136', '137', '138', '139', '140', '141', '142', '143', '144', '145', '146', '147', '148', '149', '150', '151', '152', '153', '154', '155', '156', '157', '158', '159', '160', '161', '162', '163', '164', '165', '166', '167', '168')");
        new FlywayMigrator(dataSource);
        // The replay above ran with the pragma off on SQLite, so the connection that asked for foreign keys
        // before this method was called gets it back for the append and the reads below.
        if (vendor == DatabaseVendor.SQLITE && restoreForeignKeys) {
            jdbc.execute("PRAGMA foreign_keys = ON");
        }

        List<Map<String, Object>> heads =
                jdbc.queryForList("SELECT seq, last_hash FROM chain_head WHERE tenant_id = ?", tenant.toString());
        assertEquals(1, heads.size(), "one head per tenant");
        assertEquals(
                3L,
                ((Number) heads.getFirst().get("seq")).longValue(),
                "the head is the real end of the chain, not zero");
        assertEquals(lastHash, heads.getFirst().get("last_hash"));

        JdbcAuditRecorder audit = new JdbcAuditRecorder(jdbc, vendor);
        audit.append(
                AuditEvent.of(tenant, "operator", "identity.membership.grant", "target", "four", AT.plusSeconds(3)));

        List<AuditChainEntry> chain = audit.chainAfter(tenant, 0, 10);
        assertEquals(
                List.of(1L, 2L, 3L, 4L),
                chain.stream().map(AuditChainEntry::seq).toList(),
                "the append continues the adopted chain instead of starting a second history");
        assertEquals(lastHash, chain.get(3).prevHash(), "the fourth event hangs off the third's hash");
        assertTrue(AuditChain.firstViolation(chain).isEmpty(), "the adopted head still verifies");
    }

    /** Whether the connection this scenario was handed enforces foreign keys - a SQLite-only pragma. */
    private static boolean foreignKeysEnabled(JdbcTemplate jdbc) {
        Integer enabled = jdbc.queryForObject("PRAGMA foreign_keys", Integer.class);
        return enabled != null && enabled == 1;
    }
}
