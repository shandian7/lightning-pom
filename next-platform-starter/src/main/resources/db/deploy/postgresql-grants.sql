-- Copyright 2026 LightningPom contributors
-- SPDX-License-Identifier: Apache-2.0

-- Deployment step, NOT a Flyway migration. Run once, as an administrative account, per environment.
--
-- PostgreSQL counterpart of mysql-privileges.sql, same tiers, same duty: the runtime role gets row
-- DML on the business tables, append-only (SELECT/INSERT) on the evidence tables, and read-only
-- on the audit vocabulary. PostgreSQL has row-level security available, but this deployment keeps
-- the same two-account split as MySQL rather than adding an RLS policy layer: the owner migrates,
-- the runtime role serves, and neither can rewrite what the other owns.
-- Table names are written as the MySQL original spells them; unquoted identifiers fold to
-- lowercase on both engines, so SPRING_SESSION lands on the same table the baseline creates.
--
-- The table list is asserted against db/migration/postgresql by
-- src/test/java/com/lightningpom/infra/jdbc/DeploymentPrivilegesInventoryTest.java, which walks both
-- dialects. Like the MySQL original this is a POST-migration step: PostgreSQL refuses a GRANT on a
-- table that does not exist yet.

CREATE ROLE lightningpom_app LOGIN PASSWORD 'REPLACE_ME';

GRANT SELECT, INSERT, UPDATE, DELETE ON tenant TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON enrollment_code TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON agent TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON agent_session_task TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON app_user TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON app_membership TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON app_user_mfa TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON app_user_oidc TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON operator_session TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON SPRING_SESSION TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON SPRING_SESSION_ATTRIBUTES TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON account_invitation TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON login_failure TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON login_throttle_state TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON chain_head TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON build_hook TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON build_hook_request TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON build_trigger TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON file_transfer TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON command_abort TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON command_running TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON command_run TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON asset TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON docker_registry TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON mcp_client TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON mcp_server TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON mcp_server_tool TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON kb_dataset TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON kb_document TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON kb_chunk TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ai_provider TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ai_model TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ai_provider_credential TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ai_tenant_model TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON alert_channel TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON alert_rule TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON alert_rule_owner TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON alert_rule_channel TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON alert_state TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON alert_event TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON alert_eval_lease TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON alert_delivery TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON system_backup TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON system_config TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON system_certificate TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON command_batch TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON command_batch_target TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON git_repository TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON build_config TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON build_run TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON build_release TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON build_release_batch TO lightningpom_app;
GRANT SELECT, INSERT ON build_release_step TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON build_release_file TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON build_release_rollback TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON build_release_rollback_target TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON build_schedule TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON terminal_ticket TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON script TO lightningpom_app;
GRANT SELECT, INSERT ON script_run TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON platform_role_template TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON platform_role_template_action TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON menu_item TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON tenant_role TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON tenant_role_action TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON tenant_role_menu TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON tenant_role_scope TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON tenant_role_scope_resource TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON member_role TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON platform_admin TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON platform_admin_guard TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON credential_rotation_guard TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON mcp_confirmation TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON tenant_member_rbac TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON tenant_status TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON tenant_rbac_lock TO lightningpom_app;
GRANT SELECT, INSERT ON audit_event TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON audit_outbox TO lightningpom_app;
GRANT SELECT, INSERT ON audit_read_event TO lightningpom_app;
GRANT SELECT, INSERT ON saga_step TO lightningpom_app;
GRANT SELECT ON audit_action TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON agent_metric_sample TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON agent_metric_rollup TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON agent_metric_cleanup TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON service_definition TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON service_runtime TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON script_trigger TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON tenant_variable TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON agent_label TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON agent_upgrade TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON upgrade_job TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_definition TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_stage_definition TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_run TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_stage_run TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_artifact_index TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_notification_delivery TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_stage_log_chunk TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_trigger TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_trigger_request TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_approval TO lightningpom_app;
GRANT SELECT, INSERT ON pipeline_stage_upstream_artifact TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_template TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_chain_trigger TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_chain_event TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_grant TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON cross_tenant_invite TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_template_share TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_queue_item TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_resource_lock TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_concurrency_policy TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_subrun_event TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_cross_tenant_run_link TO lightningpom_app;
GRANT SELECT, INSERT ON pipeline_cross_tenant_artifact_link TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_approval_vote TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_definition_revision TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_simulation TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pipeline_stage_retry_request TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ip_geo_dataset TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON monitor_item TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON monitor_item_channel TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON monitor_check TO lightningpom_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON monitor_notification TO lightningpom_app;

-- Schema ownership should belong to a separate, human-operated account:
--   CREATE ROLE lightningpom_migrate LOGIN PASSWORD 'REPLACE_ME';
--   GRANT ALL PRIVILEGES ON DATABASE lightningpom TO lightningpom_migrate;
--   GRANT ALL PRIVILEGES ON ALL TABLES IN SCHEMA public TO lightningpom_migrate;
--   GRANT ALL PRIVILEGES ON ALL SEQUENCES IN SCHEMA public TO lightningpom_migrate;
--
-- The application supports that split through the same three properties as on MySQL:
-- LIGHTNINGPOM_DB_MIGRATION_URL / _USERNAME / _PASSWORD name the owner connection and the main
-- datasource stays the runtime role. A blank migration URL keeps the single-connection default.
