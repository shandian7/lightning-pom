DROP TABLE IF EXISTS account_invitation CASCADE;
CREATE TABLE account_invitation (
  id varchar(36) NOT NULL,
  digest varchar(64) NOT NULL,
  tenant_id varchar(36) NOT NULL,
  login_name varchar(64) NOT NULL,
  display_name varchar(128) NOT NULL,
  roles varchar(64) NOT NULL,
  created_by varchar(36) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  expires_at_epoch_millis bigint NOT NULL,
  accepted_at_epoch_millis bigint DEFAULT NULL,
  revoked_at_epoch_millis bigint DEFAULT NULL,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uq_account_invitation_digest ON account_invitation (digest);
CREATE INDEX ix_account_invitation_tenant ON account_invitation (tenant_id,created_at_epoch_millis);
DROP TABLE IF EXISTS agent CASCADE;
CREATE TABLE agent (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  name varchar(64) NOT NULL,
  public_key varchar(256) NOT NULL,
  agent_version varchar(32) NOT NULL,
  enrolled_at_epoch_millis bigint NOT NULL,
  last_seen_at_epoch_millis bigint NOT NULL,
  revoked_at_epoch_millis bigint DEFAULT NULL,
  running_commands_advertised smallint NOT NULL DEFAULT 0,
  kind varchar(16) NOT NULL DEFAULT 'AGENT',
  active_public_key varchar(256) GENERATED ALWAYS AS (case when (revoked_at_epoch_millis is null) then lower(public_key) else NULL end) STORED,
  active_name varchar(64) GENERATED ALWAYS AS (case when (revoked_at_epoch_millis is null) then name else NULL end) STORED,
  revocation_epoch bigint NOT NULL DEFAULT 0,
  active_session_id varchar(64) DEFAULT NULL,
  active_session_owner_instance_id varchar(64) DEFAULT NULL,
  active_session_generation bigint NOT NULL DEFAULT 0,
  active_session_state varchar(16) DEFAULT NULL,
  active_session_lease_until_epoch_millis bigint DEFAULT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_agent_kind CHECK ((kind in ('AGENT','RUNNER'))),
  CONSTRAINT ck_agent_session_state CHECK ((active_session_state in ('PENDING','ACTIVE','REVOKED','CLOSED')))
);
CREATE UNIQUE INDEX uq_agent_active_public_key ON agent (active_public_key);
CREATE UNIQUE INDEX uq_agent_active_name ON agent (tenant_id,active_name);
CREATE INDEX idx_agent_session_owner ON agent (active_session_owner_instance_id,active_session_state,active_session_lease_until_epoch_millis);
DROP TABLE IF EXISTS agent_label CASCADE;
CREATE TABLE agent_label (
  tenant_id varchar(36) NOT NULL,
  agent_id varchar(36) NOT NULL,
  label_key varchar(64) NOT NULL,
  label_value varchar(256) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,agent_id,label_key)
);
CREATE INDEX idx_agent_label_value ON agent_label (tenant_id,label_key,label_value);
DROP TABLE IF EXISTS agent_metric_cleanup CASCADE;
CREATE TABLE agent_metric_cleanup (
  id varchar(32) NOT NULL,
  lease_owner varchar(64) DEFAULT NULL,
  leased_until_epoch_millis bigint DEFAULT NULL,
  last_cleaned_at_epoch_millis bigint DEFAULT NULL,
  PRIMARY KEY (id)
);
DROP TABLE IF EXISTS agent_metric_rollup CASCADE;
CREATE TABLE agent_metric_rollup (
  tenant_id varchar(36) NOT NULL,
  agent_id varchar(36) NOT NULL,
  bucket_start_epoch_millis bigint NOT NULL,
  metric varchar(16) NOT NULL,
  avg_value double precision NOT NULL,
  max_value double precision NOT NULL,
  min_value double precision NOT NULL,
  sample_count int NOT NULL,
  PRIMARY KEY (tenant_id,agent_id,bucket_start_epoch_millis,metric),
  CONSTRAINT ck_agent_metric_rollup_metric CHECK ((metric in ('CPU','LOAD1','LOAD5','LOAD15','MEMORY','DISK','PROCESS_COUNT')))
);
DROP TABLE IF EXISTS agent_metric_sample CASCADE;
CREATE TABLE agent_metric_sample (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  agent_id varchar(36) NOT NULL,
  sampled_at_epoch_millis bigint NOT NULL,
  cpu_percent double precision NOT NULL,
  load1 double precision NOT NULL,
  load5 double precision NOT NULL,
  load15 double precision NOT NULL,
  memory_total_bytes bigint NOT NULL,
  memory_used_bytes bigint NOT NULL,
  disk_total_bytes bigint NOT NULL,
  disk_used_bytes bigint NOT NULL,
  process_count int NOT NULL,
  PRIMARY KEY (tenant_id,id)
);
CREATE UNIQUE INDEX uq_agent_metric_sample_time ON agent_metric_sample (tenant_id,agent_id,sampled_at_epoch_millis);
DROP TABLE IF EXISTS agent_session_task CASCADE;
CREATE TABLE agent_session_task (
  id varchar(36) NOT NULL,
  tenant_id varchar(36) NOT NULL,
  agent_id varchar(36) NOT NULL,
  task_type varchar(16) NOT NULL,
  origin_instance_id varchar(64) NOT NULL,
  target_instance_id varchar(64) NOT NULL,
  session_id varchar(64) NOT NULL,
  generation bigint NOT NULL,
  state varchar(16) NOT NULL,
  priority int NOT NULL,
  payload_ciphertext text NOT NULL,
  payload_key_version int NOT NULL,
  result_ciphertext text,
  result_key_version int DEFAULT NULL,
  failure_kind varchar(32) DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  due_at_epoch_millis bigint NOT NULL,
  lease_until_epoch_millis bigint DEFAULT NULL,
  finished_at_epoch_millis bigint DEFAULT NULL,
  PRIMARY KEY (id),
  CONSTRAINT ck_agent_session_task_failure CHECK (((failure_kind is null) or (failure_kind in ('AGENT_UNREACHABLE','COMMAND_TIMED_OUT','RESULT_LOST','ERROR')))),
  CONSTRAINT ck_agent_session_task_state CHECK ((state in ('PENDING','LEASED','SUCCEEDED','FAILED','CANCELLED'))),
  CONSTRAINT ck_agent_session_task_type CHECK ((task_type in ('DISPATCH','DISCONNECT')))
);
CREATE INDEX idx_agent_session_task_owner_due ON agent_session_task (target_instance_id,state,priority,due_at_epoch_millis);
CREATE INDEX idx_agent_session_task_origin_done ON agent_session_task (origin_instance_id,state,finished_at_epoch_millis);
CREATE INDEX idx_agent_session_task_agent_age ON agent_session_task (tenant_id,agent_id,created_at_epoch_millis);
DROP TABLE IF EXISTS agent_upgrade CASCADE;
CREATE TABLE agent_upgrade (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  agent_id varchar(36) NOT NULL,
  package_name varchar(255) NOT NULL,
  from_version varchar(32) NOT NULL,
  to_version varchar(32) NOT NULL,
  package_sha256 varchar(64) NOT NULL,
  status varchar(16) NOT NULL,
  detail varchar(512) NOT NULL,
  lease_owner varchar(64) DEFAULT NULL,
  lease_expires_at_epoch_millis bigint DEFAULT NULL,
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_agent_upgrade_status CHECK ((status in ('PRECHECKED','STAGED','APPLYING','SUCCEEDED','FAILED','ROLLED_BACK')))
);
CREATE INDEX idx_agent_upgrade_agent_time ON agent_upgrade (tenant_id,agent_id,created_at_epoch_millis);
DROP TABLE IF EXISTS alert_channel CASCADE;
CREATE TABLE alert_channel (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  name varchar(128) NOT NULL,
  kind varchar(16) NOT NULL,
  provider varchar(16) DEFAULT NULL,
  endpoint_hint varchar(300) NOT NULL,
  config_ciphertext text NOT NULL,
  key_version int NOT NULL,
  enabled boolean NOT NULL,
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_by varchar(64) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_alert_channel_key_version CHECK ((key_version >= 1)),
  CONSTRAINT ck_alert_channel_kind CHECK ((kind in ('EMAIL','WEBHOOK'))),
  CONSTRAINT ck_alert_channel_provider CHECK (((provider is null) or (provider in ('GENERIC','DINGTALK','WECOM')))),
  CONSTRAINT ck_alert_channel_shape CHECK ((((kind = 'WEBHOOK') and (provider is not null)) or ((kind = 'EMAIL') and (provider is null))))
);
CREATE UNIQUE INDEX uq_alert_channel_name ON alert_channel (tenant_id,name);
DROP TABLE IF EXISTS alert_delivery CASCADE;
CREATE TABLE alert_delivery (
  id varchar(36) NOT NULL,
  tenant_id varchar(36) NOT NULL,
  event_id varchar(36) DEFAULT NULL,
  channel_id varchar(36) NOT NULL,
  kind varchar(16) NOT NULL,
  status varchar(16) NOT NULL,
  attempts int NOT NULL,
  resend_count int NOT NULL,
  next_attempt_at_epoch_millis bigint NOT NULL,
  last_attempt_at_epoch_millis bigint DEFAULT NULL,
  last_error varchar(400) DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT ck_alert_delivery_attempts CHECK (((attempts >= 0) and (resend_count >= 0))),
  CONSTRAINT ck_alert_delivery_kind CHECK ((kind in ('ALERT','TEST'))),
  CONSTRAINT ck_alert_delivery_status CHECK ((status in ('PENDING','SENT','DEAD')))
);
CREATE INDEX idx_alert_delivery_due ON alert_delivery (tenant_id,status,next_attempt_at_epoch_millis);
CREATE INDEX idx_alert_delivery_channel ON alert_delivery (tenant_id,channel_id);
DROP TABLE IF EXISTS alert_eval_lease CASCADE;
CREATE TABLE alert_eval_lease (
  tenant_id varchar(36) NOT NULL,
  owner varchar(64) NOT NULL,
  claimed_until_epoch_millis bigint NOT NULL,
  last_evaluated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id)
);
DROP TABLE IF EXISTS alert_event CASCADE;
CREATE TABLE alert_event (
  id varchar(36) NOT NULL,
  tenant_id varchar(36) NOT NULL,
  rule_id varchar(36) NOT NULL,
  target_key varchar(64) NOT NULL,
  state varchar(16) NOT NULL,
  value varchar(128) NOT NULL,
  threshold varchar(128) NOT NULL,
  data_untrusted boolean NOT NULL,
  evaluated_at_epoch_millis bigint NOT NULL,
  evaluator_instance varchar(64) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT ck_alert_event_state CHECK ((state in ('FIRING','RESOLVED')))
);
CREATE INDEX idx_alert_event_tenant_time ON alert_event (tenant_id,evaluated_at_epoch_millis);
CREATE INDEX idx_alert_event_rule_time ON alert_event (tenant_id,rule_id,evaluated_at_epoch_millis);
DROP TABLE IF EXISTS alert_rule CASCADE;
CREATE TABLE alert_rule (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  name varchar(128) NOT NULL,
  rule_type varchar(32) NOT NULL,
  severity varchar(16) NOT NULL,
  enabled boolean NOT NULL,
  params_json varchar(512) NOT NULL,
  repeat_minutes int NOT NULL,
  resolve_after_clean int NOT NULL,
  notify_on_resolve boolean NOT NULL,
  silent_until_epoch_millis bigint DEFAULT NULL,
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_by varchar(64) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_alert_rule_repeat CHECK (((repeat_minutes >= 5) and (repeat_minutes <= 1440))),
  CONSTRAINT ck_alert_rule_resolve CHECK (((resolve_after_clean >= 1) and (resolve_after_clean <= 10))),
  CONSTRAINT ck_alert_rule_severity CHECK ((severity in ('INFO','WARNING','CRITICAL'))),
  CONSTRAINT ck_alert_rule_type CHECK ((rule_type in ('AGENT_STALE','TRANSFER_STALLED','TRANSFER_FAILED','BUILD_FAILED','RELEASE_FAILED_OR_PARTIAL','AGENT_RESOURCE','SERVICE_FAILED','SERVICE_UNHEALTHY')))
);
CREATE UNIQUE INDEX uq_alert_rule_name ON alert_rule (tenant_id,name);
CREATE INDEX idx_alert_rule_updated ON alert_rule (tenant_id,updated_at_epoch_millis);
DROP TABLE IF EXISTS alert_rule_channel CASCADE;
CREATE TABLE alert_rule_channel (
  tenant_id varchar(36) NOT NULL,
  rule_id varchar(36) NOT NULL,
  channel_id varchar(36) NOT NULL,
  PRIMARY KEY (rule_id,channel_id)
);
CREATE INDEX fk_alert_rule_channel_rule ON alert_rule_channel (tenant_id,rule_id);
CREATE INDEX idx_alert_rule_channel_channel ON alert_rule_channel (tenant_id,channel_id);
DROP TABLE IF EXISTS alert_rule_owner CASCADE;
CREATE TABLE alert_rule_owner (
  tenant_id varchar(36) NOT NULL,
  rule_id varchar(36) NOT NULL,
  user_id varchar(36) NOT NULL,
  PRIMARY KEY (rule_id,user_id)
);
CREATE INDEX fk_alert_rule_owner_rule ON alert_rule_owner (tenant_id,rule_id);
DROP TABLE IF EXISTS alert_state CASCADE;
CREATE TABLE alert_state (
  tenant_id varchar(36) NOT NULL,
  rule_id varchar(36) NOT NULL,
  target_key varchar(64) NOT NULL,
  state varchar(16) NOT NULL,
  since_epoch_millis bigint NOT NULL,
  last_value varchar(128) NOT NULL,
  last_threshold varchar(128) NOT NULL,
  data_untrusted boolean NOT NULL,
  last_evaluated_at_epoch_millis bigint NOT NULL,
  last_evaluator varchar(64) NOT NULL,
  consecutive_clean int NOT NULL,
  PRIMARY KEY (tenant_id,rule_id,target_key),
  CONSTRAINT ck_alert_state_clean CHECK ((consecutive_clean >= 0)),
  CONSTRAINT ck_alert_state_value CHECK ((state in ('OK','FIRING')))
);
CREATE INDEX idx_alert_state_rule ON alert_state (tenant_id,rule_id);
DROP TABLE IF EXISTS app_membership CASCADE;
CREATE TABLE app_membership (
  user_id varchar(36) NOT NULL,
  tenant_id varchar(36) NOT NULL,
  role varchar(16) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (user_id,tenant_id,role),
  CONSTRAINT ck_membership_role CHECK ((role in ('OWNER','OPERATOR','OBSERVER')))
);
CREATE INDEX idx_membership_tenant ON app_membership (tenant_id,role);
DROP TABLE IF EXISTS app_user CASCADE;
CREATE TABLE app_user (
  id varchar(36) NOT NULL,
  login_name varchar(64) NOT NULL,
  display_name varchar(128) NOT NULL,
  password_hash varchar(255) DEFAULT NULL,
  identity_source varchar(16) NOT NULL,
  status varchar(16) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  password_change_required smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  CONSTRAINT ck_app_user_source CHECK ((identity_source in ('LOCAL','OIDC'))),
  CONSTRAINT ck_app_user_status CHECK ((status in ('ACTIVE','DISABLED')))
);
CREATE UNIQUE INDEX uq_app_user_login ON app_user (login_name);
DROP TABLE IF EXISTS app_user_mfa CASCADE;
CREATE TABLE app_user_mfa (
  user_id varchar(36) NOT NULL,
  secret_ciphertext varchar(512) NOT NULL,
  confirmed_at_epoch_millis bigint DEFAULT NULL,
  last_used_step bigint NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (user_id)
);
DROP TABLE IF EXISTS app_user_oidc CASCADE;
CREATE TABLE app_user_oidc (
  user_id varchar(36) NOT NULL,
  issuer varchar(255) NOT NULL,
  subject varchar(255) NOT NULL,
  email varchar(320) DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  last_login_at_epoch_millis bigint DEFAULT NULL,
  PRIMARY KEY (issuer,subject)
);
CREATE UNIQUE INDEX uq_app_user_oidc_user ON app_user_oidc (user_id,issuer);
DROP TABLE IF EXISTS asset CASCADE;
CREATE TABLE asset (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  name varchar(128) NOT NULL,
  host varchar(255) NOT NULL,
  port int NOT NULL,
  username varchar(128) NOT NULL,
  auth_type varchar(16) NOT NULL,
  secret_ciphertext text NOT NULL,
  key_version int NOT NULL,
  host_key_fingerprint varchar(128) DEFAULT NULL,
  remark varchar(512) DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  created_by varchar(64) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  updated_by varchar(64) NOT NULL,
  revision bigint NOT NULL DEFAULT 0,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_asset_auth CHECK ((auth_type in ('PASSWORD','KEY'))),
  CONSTRAINT ck_asset_port CHECK ((port between 1 and 65535))
);
CREATE UNIQUE INDEX uq_asset_name ON asset (tenant_id,name);
DROP TABLE IF EXISTS audit_action CASCADE;
CREATE TABLE audit_action (
  code varchar(64) NOT NULL,
  PRIMARY KEY (code)
);
DROP TABLE IF EXISTS audit_event CASCADE;
CREATE TABLE audit_event (
  tenant_id varchar(36) NOT NULL,
  seq bigint NOT NULL,
  event_id varchar(36) NOT NULL,
  actor varchar(64) NOT NULL,
  action varchar(64) NOT NULL,
  target varchar(256) NOT NULL,
  detail varchar(2048) NOT NULL,
  occurred_at_epoch_millis bigint NOT NULL,
  prev_hash varchar(64) NOT NULL,
  hash varchar(64) NOT NULL,
  PRIMARY KEY (tenant_id,seq)
);
CREATE INDEX idx_audit_event_occurred ON audit_event (occurred_at_epoch_millis);
CREATE INDEX fk_audit_event_action ON audit_event (action);
DROP TABLE IF EXISTS build_config CASCADE;
CREATE TABLE build_config (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  name varchar(64) NOT NULL,
  repository_id varchar(36) NOT NULL,
  branch varchar(128) NOT NULL,
  build_command text NOT NULL,
  artifact_paths varchar(1024) NOT NULL,
  retention_days int NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  created_by varchar(64) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  updated_by varchar(64) NOT NULL,
  build_type varchar(16) NOT NULL DEFAULT 'SHELL',
  dockerfile varchar(256) DEFAULT NULL,
  image_tag varchar(255) DEFAULT NULL,
  schedule_cron varchar(128) DEFAULT NULL,
  new_commit_only boolean NOT NULL DEFAULT false,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT build_config_chk_1 CHECK ((build_type in ('SHELL','DOCKER'))),
  CONSTRAINT ck_build_config_retention CHECK ((retention_days >= 1))
);
CREATE UNIQUE INDEX uq_build_config_name ON build_config (tenant_id,name);
CREATE INDEX idx_build_config_repository ON build_config (tenant_id,repository_id);
DROP TABLE IF EXISTS build_hook CASCADE;
CREATE TABLE build_hook (
  tenant_id varchar(36) NOT NULL,
  config_id varchar(36) NOT NULL,
  secret_ciphertext text NOT NULL,
  key_version int NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  updated_by varchar(64) NOT NULL,
  PRIMARY KEY (tenant_id,config_id),
  CONSTRAINT ck_build_hook_key_version CHECK ((key_version >= 1))
);
DROP TABLE IF EXISTS build_release CASCADE;
CREATE TABLE build_release (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  config_id varchar(36) NOT NULL,
  run_id varchar(36) NOT NULL,
  running_run_id varchar(36) DEFAULT NULL,
  status varchar(16) NOT NULL,
  target_agent_id varchar(36) NOT NULL,
  root_id varchar(64) NOT NULL,
  target_path varchar(512) NOT NULL,
  replace_existing boolean NOT NULL DEFAULT false,
  pre_script_id varchar(36) DEFAULT NULL,
  post_script_id varchar(36) DEFAULT NULL,
  requested_by varchar(64) NOT NULL,
  requested_at_epoch_millis bigint NOT NULL,
  finished_at_epoch_millis bigint DEFAULT NULL,
  artifact_count int NOT NULL DEFAULT 0,
  artifact_bytes bigint NOT NULL DEFAULT 0,
  failure_reason varchar(64) DEFAULT NULL,
  failure_detail varchar(256) DEFAULT NULL,
  batch_id varchar(36) DEFAULT NULL,
  started_at_epoch_millis bigint DEFAULT NULL,
  target_index int NOT NULL DEFAULT 0,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_build_release_batch_required CHECK ((batch_id is not null)),
  CONSTRAINT ck_build_release_count CHECK ((artifact_count >= 0)),
  CONSTRAINT ck_build_release_status CHECK ((status in ('RUNNING','SUCCEEDED','FAILED','CANCELLED')))
);
CREATE UNIQUE INDEX uq_build_release_target ON build_release (tenant_id,batch_id,target_agent_id,root_id,target_path);
CREATE INDEX idx_build_release_run ON build_release (tenant_id,run_id,requested_at_epoch_millis);
CREATE INDEX idx_build_release_batch ON build_release (tenant_id,batch_id);
DROP TABLE IF EXISTS build_release_batch CASCADE;
CREATE TABLE build_release_batch (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  config_id varchar(36) NOT NULL,
  run_id varchar(36) NOT NULL,
  running_run_id varchar(36) DEFAULT NULL,
  status varchar(16) NOT NULL,
  target_count int NOT NULL DEFAULT 0,
  succeeded_count int NOT NULL DEFAULT 0,
  failed_count int NOT NULL DEFAULT 0,
  pre_script_id varchar(36) DEFAULT NULL,
  post_script_id varchar(36) DEFAULT NULL,
  requested_by varchar(64) NOT NULL,
  requested_at_epoch_millis bigint NOT NULL,
  finished_at_epoch_millis bigint DEFAULT NULL,
  artifact_count int NOT NULL DEFAULT 0,
  artifact_bytes bigint NOT NULL DEFAULT 0,
  failure_reason varchar(64) DEFAULT NULL,
  failure_detail varchar(256) DEFAULT NULL,
  cancel_requested boolean NOT NULL DEFAULT false,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_build_release_batch_counts CHECK (((target_count >= 0) and (succeeded_count >= 0) and (failed_count >= 0) and ((succeeded_count + failed_count) <= target_count))),
  CONSTRAINT ck_build_release_batch_status CHECK ((status in ('RUNNING','SUCCEEDED','PARTIAL','FAILED','CANCELLED')))
);
CREATE UNIQUE INDEX uq_build_release_running ON build_release_batch (tenant_id,running_run_id);
CREATE INDEX idx_build_release_batch_run ON build_release_batch (tenant_id,run_id,requested_at_epoch_millis);
DROP TABLE IF EXISTS build_release_file CASCADE;
CREATE TABLE build_release_file (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  batch_id varchar(36) NOT NULL,
  target_id varchar(36) NOT NULL,
  relative_path varchar(512) NOT NULL,
  file_action varchar(16) NOT NULL,
  old_sha256 varchar(64) DEFAULT NULL,
  old_size_bytes bigint NOT NULL DEFAULT 0,
  backup_path varchar(512) DEFAULT NULL,
  rollback_state varchar(16) NOT NULL DEFAULT 'PENDING',
  captured_at_epoch_millis bigint NOT NULL,
  rolled_back_at_epoch_millis bigint DEFAULT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_build_release_file_action CHECK ((file_action in ('CREATED','REPLACED'))),
  CONSTRAINT ck_build_release_file_content CHECK ((((file_action = 'CREATED') and (old_sha256 is null) and (old_size_bytes = 0) and (backup_path is null)) or ((file_action = 'REPLACED') and (old_sha256 is not null) and (old_size_bytes > 0) and (backup_path is not null)))),
  CONSTRAINT ck_build_release_file_rollback_state CHECK ((rollback_state in ('PENDING','ROLLED_BACK','ROLLBACK_FAILED')))
);
CREATE UNIQUE INDEX uq_build_release_file_path ON build_release_file (tenant_id,batch_id,target_id,relative_path);
CREATE INDEX fk_build_release_file_target ON build_release_file (tenant_id,target_id);
CREATE INDEX idx_build_release_file_batch ON build_release_file (tenant_id,batch_id);
DROP TABLE IF EXISTS build_release_rollback CASCADE;
CREATE TABLE build_release_rollback (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  batch_id varchar(36) NOT NULL,
  running_batch_id varchar(36) DEFAULT NULL,
  status varchar(16) NOT NULL,
  target_count int NOT NULL DEFAULT 0,
  succeeded_count int NOT NULL DEFAULT 0,
  failed_count int NOT NULL DEFAULT 0,
  requested_by varchar(64) NOT NULL,
  requested_at_epoch_millis bigint NOT NULL,
  finished_at_epoch_millis bigint DEFAULT NULL,
  failure_reason varchar(64) DEFAULT NULL,
  failure_detail varchar(256) DEFAULT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_build_release_rollback_counts CHECK (((target_count >= 0) and (succeeded_count >= 0) and (failed_count >= 0))),
  CONSTRAINT ck_build_release_rollback_status CHECK ((status in ('RUNNING','SUCCEEDED','PARTIAL','FAILED')))
);
CREATE UNIQUE INDEX uq_build_release_rollback_running ON build_release_rollback (tenant_id,running_batch_id);
CREATE INDEX idx_build_release_rollback_batch ON build_release_rollback (tenant_id,batch_id,requested_at_epoch_millis);
DROP TABLE IF EXISTS build_release_rollback_target CASCADE;
CREATE TABLE build_release_rollback_target (
  tenant_id varchar(36) NOT NULL,
  rollback_id varchar(36) NOT NULL,
  target_id varchar(36) NOT NULL,
  PRIMARY KEY (tenant_id,rollback_id,target_id)
);
CREATE INDEX fk_build_release_rollback_target_release ON build_release_rollback_target (tenant_id,target_id);
DROP TABLE IF EXISTS build_release_step CASCADE;
CREATE TABLE build_release_step (
  seq bigint NOT NULL GENERATED BY DEFAULT AS IDENTITY,
  tenant_id varchar(36) NOT NULL,
  batch_id varchar(36) NOT NULL,
  target_id varchar(36) DEFAULT NULL,
  step varchar(16) NOT NULL,
  status varchar(16) NOT NULL,
  detail varchar(256) DEFAULT NULL,
  occurred_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (seq),
  CONSTRAINT ck_build_release_step_kind CHECK ((step in ('PRE_SCRIPT','PULL','CAPTURE','PUSH','DELETE','POST_SCRIPT','FINISH'))),
  CONSTRAINT ck_build_release_step_status CHECK ((status in ('SUCCEEDED','FAILED','SKIPPED')))
);
CREATE INDEX fk_build_release_step_target ON build_release_step (tenant_id,target_id);
CREATE INDEX idx_build_release_step_batch ON build_release_step (tenant_id,batch_id,seq);
DROP TABLE IF EXISTS build_run CASCADE;
CREATE TABLE build_run (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  config_id varchar(36) NOT NULL,
  build_no bigint NOT NULL,
  status varchar(16) NOT NULL,
  runner_id varchar(36) NOT NULL,
  requested_by varchar(64) NOT NULL,
  requested_at_epoch_millis bigint NOT NULL,
  started_at_epoch_millis bigint DEFAULT NULL,
  finished_at_epoch_millis bigint DEFAULT NULL,
  exit_code int DEFAULT NULL,
  failure_reason varchar(64) DEFAULT NULL,
  log_truncated boolean NOT NULL DEFAULT false,
  commit_sha varchar(64) DEFAULT NULL,
  source_revision bigint DEFAULT NULL,
  cancel_requested_at_epoch_millis bigint DEFAULT NULL,
  cancel_deadline_at_epoch_millis bigint DEFAULT NULL,
  cancel_ack_token varchar(64) DEFAULT NULL,
  cancel_ack_at_epoch_millis bigint DEFAULT NULL,
  cancel_ack_result varchar(32) DEFAULT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_build_run_number CHECK ((build_no >= 1)),
  CONSTRAINT ck_build_run_source_revision CHECK (((source_revision is null) or (source_revision >= 1))),
  CONSTRAINT ck_build_run_status CHECK ((status in ('QUEUED','RUNNING','SUCCEEDED','FAILED','CANCELLED','UP_TO_DATE')))
);
CREATE UNIQUE INDEX uq_build_run_number ON build_run (tenant_id,config_id,build_no);
CREATE INDEX idx_build_run_config ON build_run (tenant_id,config_id,requested_at_epoch_millis);
CREATE INDEX idx_build_run_cancel_due ON build_run (status,cancel_deadline_at_epoch_millis);
DROP TABLE IF EXISTS build_schedule CASCADE;
CREATE TABLE build_schedule (
  tenant_id varchar(36) NOT NULL,
  config_id varchar(36) NOT NULL,
  next_fire_at_epoch_millis bigint NOT NULL,
  lease_owner varchar(64) DEFAULT NULL,
  leased_until_epoch_millis bigint DEFAULT NULL,
  PRIMARY KEY (tenant_id,config_id)
);
CREATE INDEX idx_build_schedule_next_fire ON build_schedule (next_fire_at_epoch_millis);
DROP TABLE IF EXISTS build_trigger CASCADE;
CREATE TABLE build_trigger (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  config_id varchar(36) NOT NULL,
  name varchar(64) NOT NULL,
  token_hash varchar(64) NOT NULL,
  token_prefix varchar(16) NOT NULL,
  min_interval_seconds int NOT NULL DEFAULT 60,
  expires_at_epoch_millis bigint NOT NULL,
  revoked_at_epoch_millis bigint DEFAULT NULL,
  last_used_at_epoch_millis bigint DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  created_by varchar(64) NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_build_trigger_hash CHECK ((length(token_hash) = 64)),
  CONSTRAINT ck_build_trigger_interval CHECK ((min_interval_seconds between 0 and 86400))
);
CREATE UNIQUE INDEX uq_build_trigger_token ON build_trigger (token_hash);
CREATE UNIQUE INDEX uq_build_trigger_name ON build_trigger (tenant_id,config_id,name);
CREATE INDEX idx_build_trigger_config ON build_trigger (tenant_id,config_id);
DROP TABLE IF EXISTS chain_head CASCADE;
CREATE TABLE chain_head (
  tenant_id varchar(36) NOT NULL,
  seq bigint NOT NULL,
  last_hash varchar(64) NOT NULL,
  PRIMARY KEY (tenant_id)
);
DROP TABLE IF EXISTS command_abort CASCADE;
CREATE TABLE command_abort (
  command_id varchar(64) NOT NULL,
  tenant_id varchar(36) NOT NULL,
  agent_id varchar(36) NOT NULL,
  reason varchar(512) NOT NULL,
  requested_at_epoch_millis bigint NOT NULL,
  state varchar(16) NOT NULL DEFAULT 'PENDING',
  state_at_epoch_millis bigint NOT NULL DEFAULT 0,
  run_id varchar(36) DEFAULT NULL,
  stage_run_id varchar(36) DEFAULT NULL,
  attempt int NOT NULL DEFAULT 1,
  ack_token varchar(64) DEFAULT NULL,
  ack_required int NOT NULL DEFAULT 0,
  PRIMARY KEY (command_id),
  CONSTRAINT ck_command_abort_state CHECK ((state in ('PENDING','DELIVERED','EXPIRED')))
);
CREATE INDEX idx_command_abort_age ON command_abort (requested_at_epoch_millis);
DROP TABLE IF EXISTS command_batch CASCADE;
CREATE TABLE command_batch (
  id varchar(36) NOT NULL,
  tenant_id varchar(64) NOT NULL,
  script_id varchar(36) NOT NULL,
  requested_by varchar(64) NOT NULL,
  target_count int NOT NULL,
  concurrency int NOT NULL,
  timeout_millis bigint NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  cancel_requested boolean NOT NULL DEFAULT false,
  dispatch_owner varchar(64) DEFAULT NULL,
  dispatch_lease_until bigint DEFAULT NULL,
  variables_json text,
  secret_refs_json text,
  PRIMARY KEY (id),
  CONSTRAINT command_batch_concurrency CHECK ((concurrency between 1 and 10)),
  CONSTRAINT command_batch_targets CHECK ((target_count between 1 and 200)),
  CONSTRAINT command_batch_timeout CHECK ((timeout_millis between 1 and 1800000))
);
CREATE INDEX command_batch_tenant_created ON command_batch (tenant_id,created_at_epoch_millis);
DROP TABLE IF EXISTS command_batch_target CASCADE;
CREATE TABLE command_batch_target (
  batch_id varchar(36) NOT NULL,
  agent_id varchar(36) NOT NULL,
  run_id varchar(36) DEFAULT NULL,
  error varchar(256) DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (batch_id,agent_id)
);
DROP TABLE IF EXISTS command_run CASCADE;
CREATE TABLE command_run (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  agent_id varchar(36) NOT NULL,
  actor varchar(64) NOT NULL,
  command_id varchar(64) NOT NULL,
  script_id varchar(36) DEFAULT NULL,
  status varchar(16) NOT NULL,
  failure_reason varchar(64) DEFAULT NULL,
  exit_code int DEFAULT NULL,
  stdout_sha256 varchar(64) DEFAULT NULL,
  stdout_bytes int NOT NULL DEFAULT 0,
  stderr_sha256 varchar(64) DEFAULT NULL,
  stderr_bytes int NOT NULL DEFAULT 0,
  truncated boolean NOT NULL DEFAULT false,
  output_incomplete boolean NOT NULL DEFAULT false,
  created_at_epoch_millis bigint NOT NULL,
  started_at_epoch_millis bigint DEFAULT NULL,
  finished_at_epoch_millis bigint DEFAULT NULL,
  environment_dropped boolean NOT NULL DEFAULT false,
  policy_id varchar(64) DEFAULT NULL,
  cwd_root_id varchar(36) DEFAULT NULL,
  cwd_relative varchar(1024) DEFAULT NULL,
  env_names text,
  env_sha256 varchar(64) DEFAULT NULL,
  refusal_code varchar(64) DEFAULT NULL,
  refusal_field varchar(256) DEFAULT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_command_run_failure CHECK ((((status = 'FAILED') and ((failure_reason in ('EXIT_CODE','RESULT_LOST','AGENT_UNREACHABLE','ERROR','AGENT_POLICY_UNSUPPORTED')) or (failure_reason like 'POLICY\\_REFUSED:%'))) or ((status <> 'FAILED') and (failure_reason is null)))),
  CONSTRAINT ck_command_run_status CHECK ((status in ('QUEUED','RUNNING','SUCCEEDED','FAILED','ABORTED','TIMED_OUT'))),
  CONSTRAINT ck_command_run_terminal CHECK ((((status in ('SUCCEEDED','FAILED','ABORTED','TIMED_OUT')) and (finished_at_epoch_millis is not null)) or ((status in ('QUEUED','RUNNING')) and (finished_at_epoch_millis is null))))
);
CREATE INDEX idx_command_run_agent ON command_run (tenant_id,agent_id,created_at_epoch_millis);
CREATE INDEX idx_command_run_script ON command_run (tenant_id,script_id,created_at_epoch_millis);
DROP TABLE IF EXISTS command_running CASCADE;
CREATE TABLE command_running (
  tenant_id varchar(36) NOT NULL,
  command_id varchar(64) NOT NULL,
  agent_id varchar(36) NOT NULL,
  first_reported_at_epoch_millis bigint NOT NULL,
  reported_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,command_id)
);
CREATE INDEX idx_command_running_agent ON command_running (tenant_id,agent_id,reported_at_epoch_millis);
CREATE INDEX idx_command_running_age ON command_running (reported_at_epoch_millis);
DROP TABLE IF EXISTS docker_registry CASCADE;
CREATE TABLE docker_registry (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  host varchar(255) NOT NULL,
  username varchar(128) NOT NULL,
  secret_ciphertext text NOT NULL,
  key_version int NOT NULL,
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_docker_registry_key_version CHECK ((key_version >= 1))
);
CREATE UNIQUE INDEX uq_docker_registry_host ON docker_registry (tenant_id,host);
DROP TABLE IF EXISTS enrollment_code CASCADE;
CREATE TABLE enrollment_code (
  tenant_id varchar(36) NOT NULL,
  digest varchar(64) NOT NULL,
  agent_name varchar(64) NOT NULL,
  created_by varchar(64) NOT NULL,
  expires_at_epoch_millis bigint NOT NULL,
  redeemed_at_epoch_millis bigint DEFAULT NULL,
  PRIMARY KEY (tenant_id,digest)
);
CREATE UNIQUE INDEX ux_enrollment_code_digest ON enrollment_code (digest);
CREATE INDEX idx_enrollment_code_expiry ON enrollment_code (expires_at_epoch_millis);
DROP TABLE IF EXISTS file_transfer CASCADE;
CREATE TABLE file_transfer (
  transfer_id varchar(64) NOT NULL,
  tenant_id varchar(36) NOT NULL,
  agent_id varchar(36) NOT NULL,
  direction varchar(16) NOT NULL,
  path_digest varchar(64) NOT NULL,
  size_bytes bigint NOT NULL,
  sha256 varchar(64) NOT NULL,
  state varchar(16) NOT NULL,
  bytes_transferred bigint NOT NULL,
  detail varchar(512) NOT NULL,
  opened_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  cancel_requested varchar(512) NOT NULL DEFAULT '',
  progress_at_epoch_millis bigint NOT NULL DEFAULT 0,
  PRIMARY KEY (transfer_id),
  CONSTRAINT ck_file_transfer_direction CHECK ((direction in ('PUSH','PULL'))),
  CONSTRAINT ck_file_transfer_state CHECK ((state in ('IN_FLIGHT','COMPLETED','FAILED','CANCELLED')))
);
CREATE INDEX idx_file_transfer_agent ON file_transfer (tenant_id,agent_id,opened_at_epoch_millis);
CREATE INDEX idx_file_transfer_age ON file_transfer (updated_at_epoch_millis);
DROP TABLE IF EXISTS git_repository CASCADE;
CREATE TABLE git_repository (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  url varchar(512) DEFAULT NULL,
  username varchar(128) DEFAULT NULL,
  secret_ciphertext text,
  key_version int DEFAULT NULL,
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  kind varchar(8) NOT NULL DEFAULT 'GIT',
  svn_url varchar(512) DEFAULT NULL,
  svn_username varchar(128) DEFAULT NULL,
  svn_secret_ciphertext text,
  svn_key_version int DEFAULT NULL,
  svn_trust_anchor text,
  svn_depth varchar(16) DEFAULT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_git_repository_key_version CHECK ((key_version >= 1)),
  CONSTRAINT ck_git_repository_kind CHECK ((kind in ('GIT','SVN'))),
  CONSTRAINT ck_git_repository_shape CHECK ((((kind = 'GIT') and (url is not null) and (username is not null) and (secret_ciphertext is not null) and (key_version is not null) and (svn_url is null) and (svn_username is null) and (svn_secret_ciphertext is null) and (svn_key_version is null) and (svn_trust_anchor is null)) or ((kind = 'SVN') and (svn_url is not null) and (svn_username is not null) and (svn_secret_ciphertext is not null) and (svn_key_version is not null) and (url is null) and (username is null) and (secret_ciphertext is null) and (key_version is null)))),
  CONSTRAINT ck_git_repository_svn_depth CHECK ((svn_depth in ('empty','files','immediates','infinity'))),
  CONSTRAINT ck_git_repository_svn_key_version CHECK (((svn_key_version is null) or (svn_key_version >= 1)))
);
CREATE UNIQUE INDEX uq_git_repository_url ON git_repository (tenant_id,url);
CREATE UNIQUE INDEX uq_git_repository_svn_url ON git_repository (tenant_id,svn_url);
DROP TABLE IF EXISTS login_failure CASCADE;
CREATE TABLE login_failure (
  id bigint NOT NULL GENERATED BY DEFAULT AS IDENTITY,
  throttle_key varchar(64) NOT NULL,
  failed_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (id)
);
CREATE INDEX idx_login_failure_key ON login_failure (throttle_key,failed_at_epoch_millis);
CREATE INDEX idx_login_failure_at ON login_failure (failed_at_epoch_millis);
DROP TABLE IF EXISTS login_throttle_state CASCADE;
CREATE TABLE login_throttle_state (
  throttle_key varchar(64) NOT NULL,
  last_seen_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (throttle_key)
);
CREATE INDEX idx_login_throttle_state_seen ON login_throttle_state (last_seen_at_epoch_millis);
DROP TABLE IF EXISTS member_role CASCADE;
CREATE TABLE member_role (
  tenant_id varchar(36) NOT NULL,
  user_id varchar(36) NOT NULL,
  role_id varchar(36) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,user_id,role_id)
);
CREATE INDEX idx_member_role_user ON member_role (tenant_id,user_id);
CREATE INDEX idx_member_role_role ON member_role (tenant_id,role_id);
DROP TABLE IF EXISTS menu_item CASCADE;
CREATE TABLE menu_item (
  code varchar(64) NOT NULL,
  kind varchar(16) NOT NULL,
  parent_code varchar(64) DEFAULT NULL,
  route varchar(128) DEFAULT NULL,
  title_key varchar(128) NOT NULL,
  action_code varchar(64) DEFAULT NULL,
  order_no int NOT NULL,
  PRIMARY KEY (code),
  CONSTRAINT ck_menu_kind CHECK ((kind in ('PAGE','BUTTON')))
);
CREATE INDEX idx_menu_item_order ON menu_item (order_no);
DROP TABLE IF EXISTS operator_session CASCADE;
CREATE TABLE operator_session (
  id varchar(36) NOT NULL,
  session_digest varchar(64) NOT NULL,
  user_id varchar(36) NOT NULL,
  tenant_id varchar(36) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  last_seen_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uq_operator_session_digest ON operator_session (session_digest);
CREATE INDEX ix_operator_session_user_tenant ON operator_session (user_id,tenant_id);
CREATE INDEX ix_operator_session_tenant_seen ON operator_session (tenant_id,last_seen_at_epoch_millis);
CREATE INDEX ix_operator_session_last_seen ON operator_session (last_seen_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_approval CASCADE;
CREATE TABLE pipeline_approval (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  stage_run_id varchar(36) NOT NULL,
  status varchar(16) NOT NULL,
  requested_at_epoch_millis bigint NOT NULL,
  deadline_at_epoch_millis bigint NOT NULL,
  approver_ids_json text NOT NULL,
  decided_at_epoch_millis bigint DEFAULT NULL,
  decided_by varchar(64) DEFAULT NULL,
  comment varchar(512) DEFAULT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_approval_decided CHECK (((status = 'PENDING') or ((decided_at_epoch_millis is not null) and (decided_by is not null)))),
  CONSTRAINT ck_pipeline_approval_status CHECK ((status in ('PENDING','APPROVED','REJECTED','TIMED_OUT')))
);
CREATE UNIQUE INDEX uq_pipeline_approval_stage ON pipeline_approval (tenant_id,stage_run_id);
CREATE INDEX idx_pipeline_approval_due ON pipeline_approval (status,deadline_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_approval_vote CASCADE;
CREATE TABLE pipeline_approval_vote (
  tenant_id varchar(36) NOT NULL,
  approval_id varchar(36) NOT NULL,
  approver_id varchar(64) NOT NULL,
  decision varchar(16) NOT NULL,
  comment varchar(512) DEFAULT NULL,
  decided_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,approval_id,approver_id),
  CONSTRAINT ck_pipeline_approval_vote CHECK ((decision in ('APPROVE','REJECT')))
);
DROP TABLE IF EXISTS pipeline_artifact_index CASCADE;
CREATE TABLE pipeline_artifact_index (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  run_id varchar(36) NOT NULL,
  stage_run_id varchar(36) NOT NULL,
  build_run_id varchar(36) NOT NULL,
  config_id varchar(36) NOT NULL,
  build_no bigint NOT NULL,
  runner_id varchar(36) NOT NULL,
  artifact_root varchar(512) NOT NULL,
  manifest_path varchar(512) NOT NULL,
  manifest_sha256 varchar(64) NOT NULL,
  file_count int NOT NULL,
  total_bytes bigint NOT NULL,
  expires_at_epoch_millis bigint DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  attempt int NOT NULL DEFAULT 1,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_artifact_counts CHECK (((file_count >= 0) and (total_bytes >= 0)))
);
CREATE UNIQUE INDEX uq_pipeline_artifact_root ON pipeline_artifact_index (tenant_id,stage_run_id,attempt,artifact_root);
CREATE INDEX idx_pipeline_artifact_run ON pipeline_artifact_index (tenant_id,run_id);
DROP TABLE IF EXISTS pipeline_chain_event CASCADE;
CREATE TABLE pipeline_chain_event (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  chain_trigger_id varchar(36) NOT NULL,
  upstream_definition_id varchar(36) NOT NULL,
  downstream_definition_id varchar(36) NOT NULL,
  upstream_run_id varchar(36) NOT NULL,
  upstream_status varchar(16) NOT NULL,
  on_status varchar(16) NOT NULL,
  state varchar(16) NOT NULL,
  reason varchar(64) DEFAULT NULL,
  downstream_run_id varchar(36) DEFAULT NULL,
  attempts int NOT NULL DEFAULT 0,
  next_attempt_at_epoch_millis bigint DEFAULT NULL,
  claim_token varchar(64) DEFAULT NULL,
  claim_expires_at_epoch_millis bigint DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_chain_event_attempts CHECK ((attempts >= 0)),
  CONSTRAINT ck_pipeline_chain_event_state CHECK ((state in ('PENDING','CLAIMED','STARTED','SKIPPED','FAILED','EXPIRED'))),
  CONSTRAINT ck_pipeline_chain_event_status CHECK ((on_status in ('SUCCEEDED','FAILED','PARTIAL','ABNORMAL','CANCELLED','ANY'))),
  CONSTRAINT ck_pipeline_chain_event_upstream_status CHECK ((upstream_status in ('SUCCEEDED','FAILED','PARTIAL','ABNORMAL','CANCELLED')))
);
CREATE UNIQUE INDEX uq_pipeline_chain_event ON pipeline_chain_event (tenant_id,chain_trigger_id,upstream_run_id);
CREATE INDEX fk_pipeline_chain_event_downstream ON pipeline_chain_event (tenant_id,downstream_run_id);
CREATE INDEX idx_pipeline_chain_event_due ON pipeline_chain_event (state,next_attempt_at_epoch_millis);
CREATE INDEX idx_pipeline_chain_event_claim ON pipeline_chain_event (state,claim_expires_at_epoch_millis);
CREATE INDEX idx_pipeline_chain_event_upstream ON pipeline_chain_event (tenant_id,upstream_run_id);
CREATE INDEX idx_pipeline_chain_event_created ON pipeline_chain_event (tenant_id,state,created_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_chain_trigger CASCADE;
CREATE TABLE pipeline_chain_trigger (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  upstream_definition_id varchar(36) NOT NULL,
  downstream_definition_id varchar(36) NOT NULL,
  downstream_definition_version int DEFAULT NULL,
  parameter_mapping_json text NOT NULL,
  on_status varchar(16) NOT NULL,
  when_expression text,
  on_busy varchar(16) NOT NULL,
  queue_ttl_seconds int NOT NULL DEFAULT 3600,
  grant_id varchar(36) DEFAULT NULL,
  enabled boolean NOT NULL DEFAULT true,
  deleted_at_epoch_millis bigint DEFAULT NULL,
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_by varchar(64) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_chain_busy CHECK ((on_busy in ('SKIP','QUEUE'))),
  CONSTRAINT ck_pipeline_chain_self CHECK ((upstream_definition_id <> downstream_definition_id)),
  CONSTRAINT ck_pipeline_chain_status CHECK ((on_status in ('SUCCEEDED','FAILED','PARTIAL','ABNORMAL','CANCELLED','ANY')))
);
CREATE UNIQUE INDEX uq_pipeline_chain_edge ON pipeline_chain_trigger (tenant_id,upstream_definition_id,downstream_definition_id,on_status);
CREATE INDEX idx_pipeline_chain_trigger_upstream ON pipeline_chain_trigger (tenant_id,upstream_definition_id,enabled,deleted_at_epoch_millis);
CREATE INDEX idx_pipeline_chain_trigger_downstream ON pipeline_chain_trigger (tenant_id,downstream_definition_id,deleted_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_concurrency_policy CASCADE;
CREATE TABLE pipeline_concurrency_policy (
  tenant_id varchar(36) NOT NULL,
  scope varchar(16) NOT NULL,
  scope_key varchar(128) NOT NULL,
  max_active_runs int NOT NULL DEFAULT 50,
  max_active_stages int NOT NULL DEFAULT 200,
  weight int NOT NULL DEFAULT 1,
  version int NOT NULL DEFAULT 1,
  updated_by varchar(64) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,scope,scope_key),
  CONSTRAINT ck_pipeline_policy_runs CHECK ((max_active_runs > 0)),
  CONSTRAINT ck_pipeline_policy_scope CHECK ((scope in ('TENANT','DEFINITION','GLOBAL'))),
  CONSTRAINT ck_pipeline_policy_stages CHECK ((max_active_stages > 0))
);
DROP TABLE IF EXISTS pipeline_cross_tenant_artifact_link CASCADE;
CREATE TABLE pipeline_cross_tenant_artifact_link (
  id varchar(36) NOT NULL,
  run_link_id varchar(36) NOT NULL,
  parent_tenant_id varchar(36) NOT NULL,
  parent_run_id varchar(36) NOT NULL,
  parent_stage_run_id varchar(36) NOT NULL,
  child_tenant_id varchar(36) NOT NULL,
  child_run_id varchar(36) NOT NULL,
  child_stage_run_id varchar(36) NOT NULL,
  artifact_index_id varchar(36) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uq_pipeline_cross_tenant_artifact ON pipeline_cross_tenant_artifact_link (parent_tenant_id,parent_run_id,parent_stage_run_id,child_tenant_id,child_run_id,child_stage_run_id,artifact_index_id);
CREATE INDEX fk_pipeline_cross_tenant_artifact_run_link ON pipeline_cross_tenant_artifact_link (run_link_id);
CREATE INDEX fk_pipeline_cross_tenant_artifact_parent_stage ON pipeline_cross_tenant_artifact_link (parent_tenant_id,parent_stage_run_id);
CREATE INDEX fk_pipeline_cross_tenant_artifact_child_stage ON pipeline_cross_tenant_artifact_link (child_tenant_id,child_stage_run_id);
CREATE INDEX fk_pipeline_cross_tenant_artifact_index ON pipeline_cross_tenant_artifact_link (child_tenant_id,artifact_index_id);
CREATE INDEX idx_pipeline_cross_tenant_artifact_parent ON pipeline_cross_tenant_artifact_link (parent_tenant_id,parent_run_id,parent_stage_run_id);
CREATE INDEX idx_pipeline_cross_tenant_artifact_child ON pipeline_cross_tenant_artifact_link (child_tenant_id,child_run_id,artifact_index_id);
DROP TABLE IF EXISTS pipeline_cross_tenant_run_link CASCADE;
CREATE TABLE pipeline_cross_tenant_run_link (
  id varchar(36) NOT NULL,
  parent_tenant_id varchar(36) NOT NULL,
  parent_run_id varchar(36) NOT NULL,
  parent_stage_run_id varchar(36) NOT NULL,
  parent_definition_id varchar(36) NOT NULL,
  child_tenant_id varchar(36) NOT NULL,
  child_run_id varchar(36) NOT NULL,
  child_definition_id varchar(36) NOT NULL,
  grant_id varchar(36) NOT NULL,
  instance_key varchar(128) NOT NULL,
  call_depth int NOT NULL,
  mode varchar(8) NOT NULL,
  state varchar(16) NOT NULL,
  attempts int NOT NULL DEFAULT 0,
  next_attempt_at_epoch_millis bigint NOT NULL,
  claim_token varchar(64) DEFAULT NULL,
  claim_expires_at_epoch_millis bigint DEFAULT NULL,
  last_error varchar(1024) DEFAULT NULL,
  applied_at_epoch_millis bigint DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT ck_pipeline_cross_tenant_attempts CHECK ((attempts >= 0)),
  CONSTRAINT ck_pipeline_cross_tenant_depth CHECK ((call_depth between 0 and 8)),
  CONSTRAINT ck_pipeline_cross_tenant_mode CHECK ((mode in ('SYNC','ASYNC'))),
  CONSTRAINT ck_pipeline_cross_tenant_state CHECK ((state in ('PENDING','CLAIMED','APPLIED','FAILED')))
);
CREATE UNIQUE INDEX uq_pipeline_cross_tenant_parent ON pipeline_cross_tenant_run_link (parent_tenant_id,parent_run_id,parent_stage_run_id);
CREATE UNIQUE INDEX uq_pipeline_cross_tenant_child ON pipeline_cross_tenant_run_link (child_tenant_id,child_run_id);
CREATE INDEX fk_pipeline_cross_tenant_parent_stage ON pipeline_cross_tenant_run_link (parent_tenant_id,parent_stage_run_id);
CREATE INDEX idx_pipeline_cross_tenant_due ON pipeline_cross_tenant_run_link (mode,state,next_attempt_at_epoch_millis,created_at_epoch_millis);
CREATE INDEX idx_pipeline_cross_tenant_claim ON pipeline_cross_tenant_run_link (mode,state,claim_expires_at_epoch_millis);
CREATE INDEX idx_pipeline_cross_tenant_parent_run ON pipeline_cross_tenant_run_link (parent_tenant_id,parent_run_id);
DROP TABLE IF EXISTS pipeline_definition CASCADE;
CREATE TABLE pipeline_definition (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  name varchar(64) NOT NULL,
  description varchar(512) NOT NULL DEFAULT '',
  enabled boolean NOT NULL DEFAULT true,
  definition_version int NOT NULL DEFAULT 1,
  next_run_no bigint NOT NULL DEFAULT 1,
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_by varchar(64) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  deleted_at_epoch_millis bigint DEFAULT NULL,
  definition_format_version int NOT NULL DEFAULT 1,
  max_parallel_stages int NOT NULL DEFAULT 8,
  max_parallel_instances int NOT NULL DEFAULT 100,
  default_failure_policy varchar(16) NOT NULL DEFAULT 'STOP_PIPELINE',
  run_timeout_seconds int NOT NULL DEFAULT 86400,
  parameters_json text NOT NULL DEFAULT ('[]'),
  concurrency_json text NOT NULL DEFAULT ('{}'),
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_definition_next_run CHECK ((next_run_no >= 1)),
  CONSTRAINT ck_pipeline_definition_version CHECK ((definition_version >= 1))
);
CREATE UNIQUE INDEX uq_pipeline_definition_name ON pipeline_definition (tenant_id,name);
DROP TABLE IF EXISTS pipeline_definition_revision CASCADE;
CREATE TABLE pipeline_definition_revision (
  tenant_id varchar(36) NOT NULL,
  definition_id varchar(36) NOT NULL,
  version int NOT NULL,
  definition_json text NOT NULL,
  change_summary varchar(400) DEFAULT NULL,
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,definition_id,version),
  CONSTRAINT ck_pipeline_revision_size CHECK ((length(definition_json) <= 4194304))
);
CREATE INDEX idx_pipeline_revision_created ON pipeline_definition_revision (tenant_id,definition_id,created_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_grant CASCADE;
CREATE TABLE pipeline_grant (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  direction varchar(16) NOT NULL,
  counterparty_tenant_id varchar(36) NOT NULL,
  upstream_definition_id varchar(36) NOT NULL,
  downstream_definition_id varchar(36) NOT NULL,
  scopes_json text NOT NULL,
  enabled boolean NOT NULL DEFAULT true,
  expires_at_epoch_millis bigint DEFAULT NULL,
  created_by varchar(64) NOT NULL,
  approved_by varchar(64) DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_grant_direction CHECK ((direction in ('INBOUND','OUTBOUND'))),
  CONSTRAINT ck_pipeline_grant_scopes CHECK ((length(scopes_json) <= 2048))
);
CREATE UNIQUE INDEX uq_pipeline_grant_scope ON pipeline_grant (tenant_id,direction,counterparty_tenant_id,upstream_definition_id,downstream_definition_id);
CREATE INDEX idx_pipeline_grant_pair ON pipeline_grant (tenant_id,upstream_definition_id,downstream_definition_id);
CREATE INDEX idx_pipeline_grant_counterparty ON pipeline_grant (tenant_id,counterparty_tenant_id,enabled);
DROP TABLE IF EXISTS pipeline_notification_delivery CASCADE;
CREATE TABLE pipeline_notification_delivery (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  stage_run_id varchar(36) NOT NULL,
  channel_id varchar(36) NOT NULL,
  status varchar(16) NOT NULL,
  attempts int NOT NULL DEFAULT 0,
  next_attempt_at_epoch_millis bigint DEFAULT NULL,
  last_attempt_at_epoch_millis bigint DEFAULT NULL,
  last_error varchar(400) DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  send_started_at_epoch_millis bigint DEFAULT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_notification_attempts CHECK ((attempts >= 0)),
  CONSTRAINT ck_pipeline_notification_status CHECK ((status in ('PENDING','SENT','DEAD','CANCELLED')))
);
CREATE UNIQUE INDEX uq_pipeline_notification_stage ON pipeline_notification_delivery (tenant_id,stage_run_id);
CREATE INDEX idx_pipeline_notification_due ON pipeline_notification_delivery (status,next_attempt_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_queue_item CASCADE;
CREATE TABLE pipeline_queue_item (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  subject_type varchar(16) NOT NULL,
  subject_id varchar(36) NOT NULL,
  run_id varchar(36) NOT NULL,
  stage_run_id varchar(36) DEFAULT NULL,
  concurrency_key varchar(128) NOT NULL,
  priority int NOT NULL DEFAULT 5,
  state varchar(16) NOT NULL,
  queued_at_epoch_millis bigint NOT NULL,
  expires_at_epoch_millis bigint NOT NULL,
  claim_token varchar(64) DEFAULT NULL,
  claim_expires_at_epoch_millis bigint DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_queue_state CHECK ((state in ('WAITING','CLAIMED','ADMITTED','EXPIRED','CANCELLED'))),
  CONSTRAINT ck_pipeline_queue_subject CHECK ((subject_type in ('RUN','STAGE')))
);
CREATE UNIQUE INDEX uq_pipeline_queue_subject ON pipeline_queue_item (tenant_id,subject_type,subject_id);
CREATE INDEX idx_pipeline_queue_due ON pipeline_queue_item (tenant_id,state,priority,queued_at_epoch_millis);
CREATE INDEX idx_pipeline_queue_claim ON pipeline_queue_item (tenant_id,state,claim_expires_at_epoch_millis);
CREATE INDEX idx_pipeline_queue_wait ON pipeline_queue_item (state,expires_at_epoch_millis,queued_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_resource_lock CASCADE;
CREATE TABLE pipeline_resource_lock (
  tenant_id varchar(36) NOT NULL,
  lock_key varchar(128) NOT NULL,
  holder_type varchar(16) NOT NULL,
  holder_id varchar(36) NOT NULL,
  acquired_at_epoch_millis bigint NOT NULL,
  released_at_epoch_millis bigint DEFAULT NULL,
  PRIMARY KEY (tenant_id,lock_key,holder_type,holder_id),
  CONSTRAINT ck_pipeline_lock_holder CHECK ((holder_type in ('RUN','STAGE')))
);
CREATE INDEX idx_pipeline_lock_active ON pipeline_resource_lock (tenant_id,lock_key,released_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_run CASCADE;
CREATE TABLE pipeline_run (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  definition_id varchar(36) NOT NULL,
  definition_version int NOT NULL,
  definition_snapshot_json text NOT NULL,
  run_no bigint NOT NULL,
  status varchar(16) NOT NULL,
  trigger_source varchar(16) NOT NULL,
  triggered_by varchar(64) NOT NULL,
  idempotency_key varchar(128) DEFAULT NULL,
  rerun_of varchar(36) DEFAULT NULL,
  cancel_requested_at_epoch_millis bigint DEFAULT NULL,
  cancel_deadline_at_epoch_millis bigint DEFAULT NULL,
  started_at_epoch_millis bigint DEFAULT NULL,
  ended_at_epoch_millis bigint DEFAULT NULL,
  error_code varchar(64) DEFAULT NULL,
  error_message varchar(512) DEFAULT NULL,
  lease_owner_instance_id varchar(64) DEFAULT NULL,
  lease_expires_at_epoch_millis bigint DEFAULT NULL,
  heartbeat_at_epoch_millis bigint DEFAULT NULL,
  fencing_token bigint NOT NULL DEFAULT 0,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  parent_run_id varchar(36) DEFAULT NULL,
  root_run_id varchar(36) DEFAULT NULL,
  parent_stage_run_id varchar(36) DEFAULT NULL,
  call_depth int NOT NULL DEFAULT 0,
  chain_depth int NOT NULL DEFAULT 0,
  chain_trigger_id varchar(36) DEFAULT NULL,
  parameters_json text NOT NULL DEFAULT ('{}'),
  outputs_json text NOT NULL DEFAULT ('{}'),
  concurrency_key varchar(128) DEFAULT NULL,
  queue_state varchar(16) DEFAULT NULL,
  priority int NOT NULL DEFAULT 5,
  queued_at_epoch_millis bigint DEFAULT NULL,
  queue_expires_at_epoch_millis bigint DEFAULT NULL,
  chain_enqueued_at_epoch_millis bigint DEFAULT NULL,
  definition_revision int DEFAULT NULL,
  definition_format_version int NOT NULL DEFAULT 1,
  execution_mode varchar(16) NOT NULL DEFAULT 'EXECUTE',
  v1_active_slot smallint GENERATED ALWAYS AS (case when ((definition_format_version = 1) and (status in ('QUEUED','RUNNING','PAUSED'))) then 1 else NULL end) STORED,
  active_slot smallint DEFAULT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_run_concurrency CHECK (((definition_format_version = 1) or (concurrency_key is not null))),
  CONSTRAINT ck_pipeline_run_execution_mode CHECK ((execution_mode in ('EXECUTE','DRY_RUN'))),
  CONSTRAINT ck_pipeline_run_fencing CHECK ((fencing_token >= 0)),
  CONSTRAINT ck_pipeline_run_lease CHECK (((status in ('QUEUED','RUNNING','PAUSED','CANCELLING')) or (lease_expires_at_epoch_millis is null))),
  CONSTRAINT ck_pipeline_run_queue CHECK (((queue_state is null) or (queue_state in ('WAITING','ADMITTED','EXPIRED','CANCELLED')))),
  CONSTRAINT ck_pipeline_run_status CHECK ((status in ('QUEUED','RUNNING','PAUSED','CANCELLING','SUCCEEDED','FAILED','CANCELLED','PARTIAL','ABNORMAL'))),
  CONSTRAINT ck_pipeline_run_terminal CHECK (((status in ('QUEUED','RUNNING','PAUSED','CANCELLING')) or (ended_at_epoch_millis is not null))),
  CONSTRAINT ck_pipeline_run_trigger CHECK ((trigger_source in ('MANUAL','CRON','HOOK','RERUN','CHAIN','PIPELINE','API')))
);
CREATE UNIQUE INDEX uq_pipeline_run_no ON pipeline_run (tenant_id,definition_id,run_no);
CREATE UNIQUE INDEX uq_pipeline_run_idempotency ON pipeline_run (tenant_id,definition_id,idempotency_key);
CREATE UNIQUE INDEX uq_pipeline_run_key_active ON pipeline_run (tenant_id,concurrency_key,active_slot);
CREATE UNIQUE INDEX uq_pipeline_run_active ON pipeline_run (tenant_id,definition_id,v1_active_slot);
CREATE INDEX idx_pipeline_run_history ON pipeline_run (tenant_id,definition_id,run_no DESC);
CREATE INDEX idx_pipeline_run_lease ON pipeline_run (status,lease_expires_at_epoch_millis);
CREATE INDEX fk_pipeline_run_parent_stage ON pipeline_run (tenant_id,parent_stage_run_id);
CREATE INDEX idx_pipeline_run_queue ON pipeline_run (queue_state,priority,queued_at_epoch_millis);
CREATE INDEX idx_pipeline_run_parent ON pipeline_run (tenant_id,parent_run_id);
CREATE INDEX idx_pipeline_run_root ON pipeline_run (tenant_id,root_run_id);
DROP TABLE IF EXISTS pipeline_simulation CASCADE;
CREATE TABLE pipeline_simulation (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  definition_id varchar(36) NOT NULL,
  request_json text NOT NULL,
  result_json text NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  expires_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_simulation_request CHECK ((length(request_json) <= 1048576)),
  CONSTRAINT ck_pipeline_simulation_result CHECK ((length(result_json) <= 4194304))
);
CREATE INDEX fk_pipeline_simulation_definition ON pipeline_simulation (tenant_id,definition_id);
CREATE INDEX idx_pipeline_simulation_expiry ON pipeline_simulation (expires_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_stage_definition CASCADE;
CREATE TABLE pipeline_stage_definition (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  definition_id varchar(36) NOT NULL,
  stage_key varchar(64) NOT NULL,
  kind varchar(16) NOT NULL,
  position_index int NOT NULL,
  config_version int NOT NULL DEFAULT 1,
  config_json text NOT NULL,
  failure_policy varchar(16) NOT NULL,
  run_if varchar(16) NOT NULL,
  timeout_seconds int NOT NULL,
  enabled boolean NOT NULL DEFAULT true,
  parallel_group varchar(64) DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  depends_on_json text NOT NULL DEFAULT ('[]'),
  orchestration_json text NOT NULL DEFAULT ('{}'),
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_stage_failure CHECK ((failure_policy in ('STOP','CONTINUE'))),
  CONSTRAINT ck_pipeline_stage_kind CHECK ((kind in ('BUILD','SCRIPT','RELEASE','NOTIFY','APPROVAL','PIPELINE'))),
  CONSTRAINT ck_pipeline_stage_run_if CHECK ((run_if in ('ON_SUCCESS','ON_FAILURE','ALWAYS'))),
  CONSTRAINT ck_pipeline_stage_timeout CHECK ((timeout_seconds > 0))
);
CREATE UNIQUE INDEX uq_pipeline_stage_key ON pipeline_stage_definition (tenant_id,definition_id,stage_key);
CREATE UNIQUE INDEX uq_pipeline_stage_position ON pipeline_stage_definition (tenant_id,definition_id,position_index);
DROP TABLE IF EXISTS pipeline_stage_log_chunk CASCADE;
CREATE TABLE pipeline_stage_log_chunk (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  run_id varchar(36) NOT NULL,
  stage_run_id varchar(36) NOT NULL,
  seq_start bigint NOT NULL,
  seq_end bigint NOT NULL,
  encoding varchar(16) NOT NULL DEFAULT 'IDENTITY',
  content text NOT NULL,
  bytes bigint NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  attempt int NOT NULL DEFAULT 1,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_log_bytes CHECK ((bytes >= 0)),
  CONSTRAINT ck_pipeline_log_encoding CHECK ((encoding in ('IDENTITY','GZIP'))),
  CONSTRAINT ck_pipeline_log_sequence CHECK (((seq_start >= 1) and (seq_end >= seq_start)))
);
CREATE UNIQUE INDEX uq_pipeline_log_seq ON pipeline_stage_log_chunk (tenant_id,stage_run_id,attempt,seq_start);
CREATE INDEX fk_pipeline_log_run ON pipeline_stage_log_chunk (tenant_id,run_id);
CREATE INDEX idx_pipeline_log_cursor ON pipeline_stage_log_chunk (tenant_id,stage_run_id,seq_start);
CREATE INDEX idx_pipeline_log_retention ON pipeline_stage_log_chunk (created_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_stage_retry_request CASCADE;
CREATE TABLE pipeline_stage_retry_request (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  run_id varchar(36) NOT NULL,
  stage_run_id varchar(36) NOT NULL,
  instance_key varchar(128) NOT NULL,
  target_key varchar(128) NOT NULL,
  idempotency_key varchar(128) NOT NULL,
  request_sha256 varchar(64) NOT NULL,
  result_attempt int DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_stage_retry_attempt CHECK (((result_attempt is null) or (result_attempt >= 1)))
);
CREATE UNIQUE INDEX uq_pipeline_stage_retry_idempotency ON pipeline_stage_retry_request (tenant_id,run_id,idempotency_key);
CREATE INDEX fk_pipeline_stage_retry_stage ON pipeline_stage_retry_request (tenant_id,stage_run_id);
DROP TABLE IF EXISTS pipeline_stage_run CASCADE;
CREATE TABLE pipeline_stage_run (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  run_id varchar(36) NOT NULL,
  stage_definition_id varchar(36) DEFAULT NULL,
  stage_key varchar(64) NOT NULL,
  attempt int NOT NULL DEFAULT 1,
  target_key varchar(128) NOT NULL DEFAULT '',
  target_kind varchar(16) DEFAULT NULL,
  target_id varchar(36) DEFAULT NULL,
  status varchar(24) NOT NULL,
  config_version int NOT NULL DEFAULT 1,
  config_json text NOT NULL,
  resolved_config_json text NOT NULL,
  upstream_stage_run_id varchar(36) DEFAULT NULL,
  build_run_id varchar(36) DEFAULT NULL,
  release_batch_id varchar(36) DEFAULT NULL,
  script_run_id varchar(36) DEFAULT NULL,
  command_run_id varchar(36) DEFAULT NULL,
  notification_delivery_id varchar(36) DEFAULT NULL,
  runner_id varchar(36) DEFAULT NULL,
  log_cursor bigint NOT NULL DEFAULT 1,
  log_bytes bigint NOT NULL DEFAULT 0,
  build_log_cursor bigint NOT NULL DEFAULT 0,
  log_truncated boolean NOT NULL DEFAULT false,
  artifact_count int NOT NULL DEFAULT 0,
  error_code varchar(64) DEFAULT NULL,
  error_message varchar(512) DEFAULT NULL,
  reason varchar(64) DEFAULT NULL,
  timeout_deadline_at_epoch_millis bigint DEFAULT NULL,
  cancel_requested_at_epoch_millis bigint DEFAULT NULL,
  cancel_ack_token varchar(64) DEFAULT NULL,
  cancel_ack_at_epoch_millis bigint DEFAULT NULL,
  cancel_ack_result varchar(24) DEFAULT NULL,
  started_at_epoch_millis bigint DEFAULT NULL,
  ended_at_epoch_millis bigint DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  release_batch_ids_json text,
  instance_key varchar(128) NOT NULL DEFAULT '',
  instance_index int NOT NULL DEFAULT 0,
  matrix_values_json text NOT NULL DEFAULT ('{}'),
  max_attempts int NOT NULL DEFAULT 1,
  current_attempt int NOT NULL DEFAULT 1,
  next_retry_at_epoch_millis bigint DEFAULT NULL,
  last_failure_code varchar(64) DEFAULT NULL,
  row_role varchar(16) NOT NULL DEFAULT 'ATTEMPT',
  aggregate_stage_run_id varchar(36) DEFAULT NULL,
  parent_stage_run_id varchar(36) DEFAULT NULL,
  sub_run_id varchar(36) DEFAULT NULL,
  condition_result varchar(16) DEFAULT NULL,
  join_result varchar(16) DEFAULT NULL,
  outputs_json text NOT NULL DEFAULT ('{}'),
  concurrency_key varchar(128) DEFAULT NULL,
  queue_state varchar(16) DEFAULT NULL,
  priority int NOT NULL DEFAULT 5,
  queued_at_epoch_millis bigint DEFAULT NULL,
  queue_expires_at_epoch_millis bigint DEFAULT NULL,
  claim_token varchar(64) DEFAULT NULL,
  claim_expires_at_epoch_millis bigint DEFAULT NULL,
  aggregate_slot smallint GENERATED ALWAYS AS (case when (row_role = 'AGGREGATE') then 1 else NULL end) STORED,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_stage_attempt CHECK ((((row_role = 'AGGREGATE') and (attempt = 0)) or ((row_role = 'ATTEMPT') and (attempt >= 1)))),
  CONSTRAINT ck_pipeline_stage_attempts CHECK (((max_attempts between 1 and 10) and (current_attempt >= 1))),
  CONSTRAINT ck_pipeline_stage_cancel CHECK ((cancel_ack_result in ('PENDING','EXITED','ALREADY_EXITED','NOT_FOUND','UNREACHABLE','TIMEOUT'))),
  CONSTRAINT ck_pipeline_stage_queue CHECK (((queue_state is null) or (queue_state in ('WAITING','ADMITTED','EXPIRED','CANCELLED')))),
  CONSTRAINT ck_pipeline_stage_role CHECK ((row_role in ('AGGREGATE','ATTEMPT'))),
  CONSTRAINT ck_pipeline_stage_status CHECK ((status in ('PENDING','QUEUED','RUNNING','WAITING_APPROVAL','SUCCEEDED','FAILED','SKIPPED','CANCELLED','PARTIAL','ABNORMAL'))),
  CONSTRAINT ck_pipeline_stage_target CHECK ((target_kind in ('AGENT','RUNNER','CHANNEL'))),
  CONSTRAINT ck_pipeline_stage_terminal CHECK (((status in ('PENDING','QUEUED','RUNNING','WAITING_APPROVAL')) or (ended_at_epoch_millis is not null)))
);
CREATE UNIQUE INDEX uq_pipeline_stage_attempt ON pipeline_stage_run (tenant_id,run_id,stage_key,instance_key,target_key,attempt);
CREATE UNIQUE INDEX uq_pipeline_stage_aggregate ON pipeline_stage_run (tenant_id,run_id,stage_key,instance_key,target_key,aggregate_slot);
CREATE INDEX fk_pipeline_stage_run_definition ON pipeline_stage_run (tenant_id,stage_definition_id);
CREATE INDEX idx_pipeline_stage_run_order ON pipeline_stage_run (tenant_id,run_id,id);
CREATE INDEX idx_pipeline_stage_timeout ON pipeline_stage_run (status,timeout_deadline_at_epoch_millis);
CREATE INDEX idx_pipeline_stage_instance ON pipeline_stage_run (tenant_id,run_id,stage_key,instance_key);
CREATE INDEX idx_pipeline_stage_parent ON pipeline_stage_run (tenant_id,parent_stage_run_id);
CREATE INDEX idx_pipeline_stage_aggregate ON pipeline_stage_run (tenant_id,aggregate_stage_run_id);
CREATE INDEX idx_pipeline_stage_retry ON pipeline_stage_run (tenant_id,run_id,next_retry_at_epoch_millis);
CREATE INDEX idx_pipeline_stage_queue ON pipeline_stage_run (tenant_id,queue_state,priority,queued_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_stage_upstream_artifact CASCADE;
CREATE TABLE pipeline_stage_upstream_artifact (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  run_id varchar(36) NOT NULL,
  stage_run_id varchar(36) NOT NULL,
  upstream_stage_run_id varchar(36) NOT NULL,
  artifact_index_id varchar(36) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id)
);
CREATE UNIQUE INDEX uq_pipeline_upstream_artifact ON pipeline_stage_upstream_artifact (tenant_id,stage_run_id,upstream_stage_run_id,artifact_index_id);
CREATE INDEX fk_pipeline_upstream_source ON pipeline_stage_upstream_artifact (tenant_id,upstream_stage_run_id);
CREATE INDEX idx_pipeline_upstream_run ON pipeline_stage_upstream_artifact (tenant_id,run_id);
CREATE INDEX fk_pipeline_upstream_artifact ON pipeline_stage_upstream_artifact (tenant_id,artifact_index_id);
DROP TABLE IF EXISTS pipeline_subrun_event CASCADE;
CREATE TABLE pipeline_subrun_event (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  parent_run_id varchar(36) NOT NULL,
  parent_stage_run_id varchar(36) NOT NULL,
  sub_run_id varchar(36) NOT NULL,
  state varchar(16) NOT NULL,
  payload_json text NOT NULL,
  claim_token varchar(64) DEFAULT NULL,
  claim_expires_at_epoch_millis bigint DEFAULT NULL,
  applied_at_epoch_millis bigint DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_subrun_event_state CHECK ((state in ('PENDING','CLAIMED','APPLIED','FAILED')))
);
CREATE UNIQUE INDEX uq_pipeline_subrun_event ON pipeline_subrun_event (tenant_id,parent_run_id,parent_stage_run_id,sub_run_id);
CREATE INDEX fk_pipeline_subrun_event_stage ON pipeline_subrun_event (tenant_id,parent_stage_run_id);
CREATE INDEX fk_pipeline_subrun_event_child ON pipeline_subrun_event (tenant_id,sub_run_id);
CREATE INDEX idx_pipeline_subrun_event_due ON pipeline_subrun_event (tenant_id,state,created_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_template CASCADE;
CREATE TABLE pipeline_template (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  name varchar(64) NOT NULL,
  description varchar(512) NOT NULL DEFAULT '',
  template_version int NOT NULL DEFAULT 1,
  stages_json text NOT NULL,
  created_by varchar(64) NOT NULL,
  updated_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  deleted_at_epoch_millis bigint DEFAULT NULL,
  definition_format_version int NOT NULL DEFAULT 1,
  max_parallel_stages int NOT NULL DEFAULT 8,
  max_parallel_instances int NOT NULL DEFAULT 100,
  default_failure_policy varchar(16) NOT NULL DEFAULT 'STOP_PIPELINE',
  run_timeout_seconds int NOT NULL DEFAULT 86400,
  parameters_json text NOT NULL DEFAULT ('[]'),
  concurrency_json text NOT NULL DEFAULT ('{}'),
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_template_version CHECK ((template_version >= 1))
);
CREATE UNIQUE INDEX uq_pipeline_template_name ON pipeline_template (tenant_id,name);
DROP TABLE IF EXISTS pipeline_template_share CASCADE;
CREATE TABLE pipeline_template_share (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  template_id varchar(36) NOT NULL,
  grantee_tenant_id varchar(36) NOT NULL,
  scopes_json text NOT NULL,
  enabled boolean NOT NULL DEFAULT true,
  expires_at_epoch_millis bigint DEFAULT NULL,
  created_by varchar(64) NOT NULL,
  approved_by varchar(64) DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_template_share_scopes CHECK ((length(scopes_json) <= 2048))
);
CREATE UNIQUE INDEX uq_pipeline_template_share ON pipeline_template_share (tenant_id,template_id,grantee_tenant_id);
CREATE INDEX idx_pipeline_template_share_grantee ON pipeline_template_share (grantee_tenant_id,enabled,expires_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_trigger CASCADE;
CREATE TABLE pipeline_trigger (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  definition_id varchar(36) NOT NULL,
  kind varchar(8) NOT NULL,
  cron_expression varchar(128) DEFAULT NULL,
  timezone varchar(64) DEFAULT NULL,
  secret_ciphertext text,
  secret_key_version varchar(64) DEFAULT NULL,
  enabled boolean NOT NULL DEFAULT true,
  next_fire_at_epoch_millis bigint DEFAULT NULL,
  last_fired_at_epoch_millis bigint DEFAULT NULL,
  last_missed_at_epoch_millis bigint DEFAULT NULL,
  min_interval_seconds int NOT NULL DEFAULT 0,
  claim_token varchar(64) DEFAULT NULL,
  claim_expires_at_epoch_millis bigint DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_pipeline_trigger_cron CHECK (((kind <> 'CRON') or ((cron_expression is not null) and (timezone is not null) and (next_fire_at_epoch_millis is not null)))),
  CONSTRAINT ck_pipeline_trigger_interval CHECK ((min_interval_seconds between 0 and 86400)),
  CONSTRAINT ck_pipeline_trigger_kind CHECK ((kind in ('CRON','HOOK'))),
  CONSTRAINT ck_pipeline_trigger_secret CHECK (((kind <> 'HOOK') or ((secret_ciphertext is not null) and (secret_key_version is not null))))
);
CREATE UNIQUE INDEX uq_pipeline_trigger_kind ON pipeline_trigger (tenant_id,definition_id,kind);
CREATE UNIQUE INDEX uq_pipeline_trigger_id ON pipeline_trigger (id);
CREATE INDEX idx_pipeline_trigger_due ON pipeline_trigger (enabled,kind,next_fire_at_epoch_millis);
DROP TABLE IF EXISTS pipeline_trigger_request CASCADE;
CREATE TABLE pipeline_trigger_request (
  tenant_id varchar(36) NOT NULL,
  trigger_id varchar(36) NOT NULL,
  idempotency_key varchar(128) NOT NULL,
  timestamp_epoch_millis bigint NOT NULL,
  body_sha256 varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,trigger_id,idempotency_key),
  CONSTRAINT ck_pipeline_trigger_request_hash CHECK ((length(body_sha256) = 64))
);
CREATE INDEX idx_pipeline_trigger_request_created ON pipeline_trigger_request (created_at_epoch_millis);
DROP TABLE IF EXISTS platform_admin CASCADE;
CREATE TABLE platform_admin (
  user_id varchar(36) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  created_by varchar(36) DEFAULT NULL,
  PRIMARY KEY (user_id)
);
DROP TABLE IF EXISTS platform_admin_guard CASCADE;
CREATE TABLE platform_admin_guard (
  id bigint NOT NULL,
  version bigint NOT NULL,
  PRIMARY KEY (id)
);
DROP TABLE IF EXISTS platform_role_template CASCADE;
CREATE TABLE platform_role_template (
  id varchar(36) NOT NULL,
  slug varchar(64) NOT NULL,
  name_key varchar(128) NOT NULL,
  builtin boolean NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uq_platform_role_template_slug ON platform_role_template (slug);
DROP TABLE IF EXISTS platform_role_template_action CASCADE;
CREATE TABLE platform_role_template_action (
  template_id varchar(36) NOT NULL,
  action varchar(64) NOT NULL,
  PRIMARY KEY (template_id,action)
);
DROP TABLE IF EXISTS script CASCADE;
CREATE TABLE script (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  name varchar(64) NOT NULL,
  description varchar(512) NOT NULL,
  body text NOT NULL,
  kind varchar(16) NOT NULL DEFAULT 'SHELL',
  default_args varchar(512) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  created_by varchar(64) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  updated_by varchar(64) NOT NULL,
  revision bigint NOT NULL DEFAULT 0,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_script_kind CHECK ((kind in ('SHELL','ARGV')))
);
CREATE UNIQUE INDEX uq_script_name ON script (tenant_id,name);
DROP TABLE IF EXISTS script_run CASCADE;
CREATE TABLE script_run (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  script_id varchar(36) NOT NULL,
  agent_id varchar(36) NOT NULL,
  command_id varchar(64) NOT NULL,
  actor varchar(64) NOT NULL,
  started_at_epoch_millis bigint NOT NULL,
  exit_code int DEFAULT NULL,
  status varchar(16) NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_script_run_status CHECK ((status in ('COMPLETED','FAILED','ABORTED','TIMED_OUT')))
);
CREATE INDEX idx_script_run_script ON script_run (tenant_id,script_id,started_at_epoch_millis);
DROP TABLE IF EXISTS script_trigger CASCADE;
CREATE TABLE script_trigger (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  script_id varchar(36) NOT NULL,
  name varchar(64) NOT NULL,
  token_hash varchar(64) NOT NULL,
  token_prefix varchar(16) NOT NULL,
  agent_id varchar(36) NOT NULL,
  variables_json text,
  min_interval_seconds int NOT NULL DEFAULT 60,
  expires_at_epoch_millis bigint DEFAULT NULL,
  revoked_at_epoch_millis bigint DEFAULT NULL,
  last_used_at_epoch_millis bigint DEFAULT NULL,
  created_at_epoch_millis bigint NOT NULL,
  created_by varchar(64) NOT NULL,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_script_trigger_hash CHECK ((length(token_hash) = 64)),
  CONSTRAINT ck_script_trigger_interval CHECK ((min_interval_seconds between 0 and 86400))
);
CREATE UNIQUE INDEX uq_script_trigger_token ON script_trigger (token_hash);
CREATE UNIQUE INDEX uq_script_trigger_name ON script_trigger (tenant_id,script_id,name);
CREATE INDEX idx_script_trigger_script ON script_trigger (tenant_id,script_id);
DROP TABLE IF EXISTS service_definition CASCADE;
CREATE TABLE service_definition (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  agent_id varchar(36) NOT NULL,
  name varchar(128) NOT NULL,
  run_mode varchar(16) NOT NULL,
  main_class varchar(255) DEFAULT NULL,
  jvm_args varchar(2048) DEFAULT NULL,
  args varchar(4096) DEFAULT NULL,
  command text,
  script_id varchar(36) DEFAULT NULL,
  working_directory varchar(512) NOT NULL,
  environment_ciphertext text,
  environment_key_version int DEFAULT NULL,
  restart_policy varchar(16) NOT NULL,
  auto_start int NOT NULL,
  log_max_bytes bigint NOT NULL,
  log_keep_files int NOT NULL,
  version bigint NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  created_by varchar(64) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  updated_by varchar(64) NOT NULL,
  probe_kind varchar(16) NOT NULL DEFAULT 'NONE',
  probe_port int DEFAULT NULL,
  probe_path varchar(256) DEFAULT NULL,
  probe_interval_seconds int NOT NULL DEFAULT 30,
  probe_failure_threshold int NOT NULL DEFAULT 3,
  PRIMARY KEY (tenant_id,id),
  CONSTRAINT ck_service_definition_log_bytes CHECK ((log_max_bytes >= 1024)),
  CONSTRAINT ck_service_definition_log_files CHECK ((log_keep_files between 1 and 50)),
  CONSTRAINT ck_service_definition_probe_interval CHECK ((probe_interval_seconds between 5 and 300)),
  CONSTRAINT ck_service_definition_probe_kind CHECK ((probe_kind in ('NONE','TCP','HTTP'))),
  CONSTRAINT ck_service_definition_probe_port CHECK (((probe_port is null) or (probe_port between 1 and 65535))),
  CONSTRAINT ck_service_definition_probe_shape CHECK ((((probe_kind = 'NONE') and (probe_port is null) and (probe_path is null)) or ((probe_kind = 'TCP') and (probe_port is not null) and (probe_path is null)) or ((probe_kind = 'HTTP') and (probe_port is not null) and (probe_path is not null)))),
  CONSTRAINT ck_service_definition_probe_threshold CHECK ((probe_failure_threshold between 1 and 10)),
  CONSTRAINT ck_service_definition_restart CHECK ((restart_policy in ('ON_FAILURE','ALWAYS','NEVER'))),
  CONSTRAINT ck_service_definition_run_mode CHECK ((run_mode in ('JAR','FILE','SCRIPT'))),
  CONSTRAINT ck_service_definition_version CHECK ((version >= 1))
);
CREATE UNIQUE INDEX uq_service_definition_name ON service_definition (tenant_id,agent_id,name);
CREATE INDEX idx_service_definition_agent ON service_definition (tenant_id,agent_id);
DROP TABLE IF EXISTS service_runtime CASCADE;
CREATE TABLE service_runtime (
  tenant_id varchar(36) NOT NULL,
  service_id varchar(36) NOT NULL,
  agent_id varchar(36) NOT NULL,
  desired_state varchar(16) NOT NULL,
  actual_state varchar(16) NOT NULL,
  pid bigint DEFAULT NULL,
  exit_code int DEFAULT NULL,
  restart_count int NOT NULL,
  crash_timestamps text,
  last_error varchar(512) DEFAULT NULL,
  reported_at_epoch_millis bigint NOT NULL,
  definition_version bigint NOT NULL,
  health varchar(16) NOT NULL DEFAULT 'UNKNOWN',
  probe_error varchar(512) DEFAULT NULL,
  PRIMARY KEY (tenant_id,service_id),
  CONSTRAINT ck_service_runtime_actual CHECK ((actual_state in ('STARTING','RUNNING','STOPPING','STOPPED','FAILED'))),
  CONSTRAINT ck_service_runtime_definition_version CHECK ((definition_version >= 1)),
  CONSTRAINT ck_service_runtime_desired CHECK ((desired_state in ('RUNNING','STOPPED'))),
  CONSTRAINT ck_service_runtime_health CHECK ((health in ('UNKNOWN','HEALTHY','UNHEALTHY'))),
  CONSTRAINT ck_service_runtime_restart_count CHECK ((restart_count >= 0))
);
CREATE INDEX idx_service_runtime_agent ON service_runtime (tenant_id,agent_id);
DROP TABLE IF EXISTS SPRING_SESSION CASCADE;
CREATE TABLE SPRING_SESSION (
  PRIMARY_ID char(36) NOT NULL,
  SESSION_ID char(36) NOT NULL,
  CREATION_TIME bigint NOT NULL,
  LAST_ACCESS_TIME bigint NOT NULL,
  MAX_INACTIVE_INTERVAL int NOT NULL,
  EXPIRY_TIME bigint NOT NULL,
  PRINCIPAL_NAME varchar(100) DEFAULT NULL,
  PRIMARY KEY (PRIMARY_ID)
);
CREATE UNIQUE INDEX SPRING_SESSION_IX1 ON SPRING_SESSION (SESSION_ID);
CREATE INDEX SPRING_SESSION_IX2 ON SPRING_SESSION (EXPIRY_TIME);
CREATE INDEX SPRING_SESSION_IX3 ON SPRING_SESSION (PRINCIPAL_NAME);
DROP TABLE IF EXISTS SPRING_SESSION_ATTRIBUTES CASCADE;
CREATE TABLE SPRING_SESSION_ATTRIBUTES (
  SESSION_PRIMARY_ID char(36) NOT NULL,
  ATTRIBUTE_NAME varchar(200) NOT NULL,
  ATTRIBUTE_BYTES bytea NOT NULL,
  PRIMARY KEY (SESSION_PRIMARY_ID,ATTRIBUTE_NAME)
);
DROP TABLE IF EXISTS system_backup CASCADE;
CREATE TABLE system_backup (
  id varchar(36) NOT NULL,
  format_version int NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  size_bytes bigint NOT NULL,
  sha256 varchar(64) NOT NULL,
  storage_path varchar(512) NOT NULL,
  status varchar(16) NOT NULL,
  created_by varchar(64) NOT NULL,
  note varchar(256) DEFAULT NULL,
  remote_key varchar(512) DEFAULT NULL,
  PRIMARY KEY (id),
  CONSTRAINT ck_system_backup_format CHECK ((format_version >= 1)),
  CONSTRAINT ck_system_backup_sha CHECK ((length(sha256) = 64)),
  CONSTRAINT ck_system_backup_size CHECK ((size_bytes >= 0)),
  CONSTRAINT ck_system_backup_status CHECK ((status in ('READY','RESTORE_STAGED','FAILED')))
);
CREATE INDEX idx_system_backup_created ON system_backup (created_at_epoch_millis);
DROP TABLE IF EXISTS system_certificate CASCADE;
CREATE TABLE system_certificate (
  id varchar(36) NOT NULL,
  name varchar(128) NOT NULL,
  purpose varchar(64) NOT NULL,
  not_before_epoch_millis bigint NOT NULL,
  not_after_epoch_millis bigint NOT NULL,
  fingerprint varchar(64) NOT NULL,
  sealed_certificate text NOT NULL,
  sealed_private_key text NOT NULL,
  enabled boolean NOT NULL,
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_by varchar(64) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT ck_system_certificate_fingerprint CHECK ((length(fingerprint) = 64)),
  CONSTRAINT ck_system_certificate_window CHECK ((not_after_epoch_millis > not_before_epoch_millis))
);
CREATE INDEX idx_system_certificate_not_after ON system_certificate (not_after_epoch_millis);
DROP TABLE IF EXISTS system_config CASCADE;
CREATE TABLE system_config (
  config_key varchar(64) NOT NULL,
  config_value varchar(512) NOT NULL,
  updated_by varchar(64) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (config_key)
);
DROP TABLE IF EXISTS tenant CASCADE;
CREATE TABLE tenant (
  id varchar(36) NOT NULL,
  display_name varchar(128) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uq_tenant_display_name ON tenant (display_name);
DROP TABLE IF EXISTS tenant_member_rbac CASCADE;
CREATE TABLE tenant_member_rbac (
  tenant_id varchar(36) NOT NULL,
  user_id varchar(36) NOT NULL,
  marked_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,user_id)
);
DROP TABLE IF EXISTS tenant_rbac_lock CASCADE;
CREATE TABLE tenant_rbac_lock (
  tenant_id varchar(36) NOT NULL,
  version bigint NOT NULL,
  PRIMARY KEY (tenant_id)
);
DROP TABLE IF EXISTS tenant_role CASCADE;
CREATE TABLE tenant_role (
  id varchar(36) NOT NULL,
  tenant_id varchar(36) NOT NULL,
  template_id varchar(36) DEFAULT NULL,
  slug varchar(64) NOT NULL,
  name_key varchar(128) NOT NULL,
  builtin boolean NOT NULL,
  version bigint NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  created_by varchar(36) NOT NULL,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uq_tenant_role_slug ON tenant_role (tenant_id,slug);
CREATE UNIQUE INDEX uq_tenant_role_tenant_id ON tenant_role (tenant_id,id);
CREATE INDEX idx_tenant_role_tenant ON tenant_role (tenant_id);
DROP TABLE IF EXISTS tenant_role_action CASCADE;
CREATE TABLE tenant_role_action (
  tenant_id varchar(36) NOT NULL,
  role_id varchar(36) NOT NULL,
  action varchar(64) NOT NULL,
  PRIMARY KEY (tenant_id,role_id,action)
);
DROP TABLE IF EXISTS tenant_role_menu CASCADE;
CREATE TABLE tenant_role_menu (
  tenant_id varchar(36) NOT NULL,
  role_id varchar(36) NOT NULL,
  menu_code varchar(64) NOT NULL,
  PRIMARY KEY (tenant_id,role_id,menu_code)
);
CREATE INDEX fk_tenant_role_menu_item ON tenant_role_menu (menu_code);
DROP TABLE IF EXISTS tenant_role_scope CASCADE;
CREATE TABLE tenant_role_scope (
  tenant_id varchar(36) NOT NULL,
  role_id varchar(36) NOT NULL,
  resource_type varchar(32) NOT NULL,
  kind varchar(16) NOT NULL,
  PRIMARY KEY (tenant_id,role_id,resource_type),
  CONSTRAINT ck_role_scope_kind CHECK ((kind in ('TENANT','SELF','CUSTOM')))
);
CREATE INDEX idx_tenant_role_scope_role ON tenant_role_scope (tenant_id,role_id);
DROP TABLE IF EXISTS tenant_role_scope_resource CASCADE;
CREATE TABLE tenant_role_scope_resource (
  tenant_id varchar(36) NOT NULL,
  role_id varchar(36) NOT NULL,
  resource_type varchar(32) NOT NULL,
  resource_id varchar(36) NOT NULL,
  PRIMARY KEY (tenant_id,role_id,resource_type,resource_id)
);
DROP TABLE IF EXISTS tenant_status CASCADE;
CREATE TABLE tenant_status (
  tenant_id varchar(36) NOT NULL,
  status varchar(16) NOT NULL,
  changed_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id),
  CONSTRAINT ck_tenant_status CHECK ((status in ('ACTIVE','SUSPENDED')))
);
DROP TABLE IF EXISTS tenant_variable CASCADE;
CREATE TABLE tenant_variable (
  tenant_id varchar(36) NOT NULL,
  var_key varchar(64) NOT NULL,
  plain_value varchar(4096) DEFAULT NULL,
  sealed_value text,
  key_version int DEFAULT NULL,
  is_secret boolean NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  created_by varchar(64) NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  updated_by varchar(64) NOT NULL,
  PRIMARY KEY (tenant_id,var_key),
  CONSTRAINT ck_tenant_variable_key_version CHECK (((key_version is null) or (key_version >= 1))),
  CONSTRAINT ck_tenant_variable_shape CHECK ((((is_secret = false) and (plain_value is not null) and (sealed_value is null) and (key_version is null)) or ((is_secret = true) and (plain_value is null) and (sealed_value is not null) and (key_version is not null))))
);
DROP TABLE IF EXISTS terminal_ticket CASCADE;
CREATE TABLE terminal_ticket (
  token_digest varchar(64) NOT NULL,
  tenant_id varchar(36) NOT NULL,
  user_id varchar(64) NOT NULL,
  asset_id varchar(36) NOT NULL,
  expires_at_epoch_millis bigint NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  session_digest varchar(64) DEFAULT NULL,
  PRIMARY KEY (token_digest)
);
CREATE INDEX ix_terminal_ticket_expiry ON terminal_ticket (expires_at_epoch_millis);
DROP TABLE IF EXISTS upgrade_job CASCADE;
CREATE TABLE upgrade_job (
  id varchar(36) NOT NULL,
  target varchar(16) NOT NULL,
  tenant_id varchar(36) DEFAULT NULL,
  agent_id varchar(36) DEFAULT NULL,
  from_version varchar(32) NOT NULL,
  to_version varchar(32) NOT NULL,
  stage varchar(24) NOT NULL,
  percent int NOT NULL DEFAULT 0,
  detail varchar(512) NOT NULL,
  package_name varchar(255) NOT NULL,
  package_sha256 varchar(64) NOT NULL,
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT ck_upgrade_job_stage CHECK ((stage in ('PENDING','DOWNLOADING','VERIFYING','STAGED','APPLYING','SWAPPING','HEALTH_CHECK','SUCCEEDED','FAILED','ROLLED_BACK','CANCELLED'))),
  CONSTRAINT ck_upgrade_job_target CHECK ((target in ('PLATFORM','AGENT')))
);
CREATE INDEX idx_upgrade_job_target_time ON upgrade_job (target,updated_at_epoch_millis DESC);
CREATE INDEX idx_upgrade_job_tenant ON upgrade_job (tenant_id,updated_at_epoch_millis DESC);

INSERT INTO audit_action (code) VALUES ('agent.file.chmod');
INSERT INTO audit_action (code) VALUES ('agent.file.delete');
INSERT INTO audit_action (code) VALUES ('agent.file.rename');
INSERT INTO audit_action (code) VALUES ('agent.file.write');
INSERT INTO audit_action (code) VALUES ('agent.register');
INSERT INTO audit_action (code) VALUES ('agent.revoke');
INSERT INTO audit_action (code) VALUES ('agent.upgrade.observe');
INSERT INTO audit_action (code) VALUES ('agent.upgrade.precheck');
INSERT INTO audit_action (code) VALUES ('agent.upgrade.start');
INSERT INTO audit_action (code) VALUES ('alert.channel.create');
INSERT INTO audit_action (code) VALUES ('alert.channel.delete');
INSERT INTO audit_action (code) VALUES ('alert.channel.test');
INSERT INTO audit_action (code) VALUES ('alert.channel.update');
INSERT INTO audit_action (code) VALUES ('alert.delivery.resend');
INSERT INTO audit_action (code) VALUES ('alert.rule.create');
INSERT INTO audit_action (code) VALUES ('alert.rule.delete');
INSERT INTO audit_action (code) VALUES ('alert.rule.silence');
INSERT INTO audit_action (code) VALUES ('alert.rule.update');
INSERT INTO audit_action (code) VALUES ('asset.create');
INSERT INTO audit_action (code) VALUES ('asset.credential.rotate');
INSERT INTO audit_action (code) VALUES ('asset.delete');
INSERT INTO audit_action (code) VALUES ('asset.host_key.pin');
INSERT INTO audit_action (code) VALUES ('asset.host_key.reset');
INSERT INTO audit_action (code) VALUES ('asset.update');
INSERT INTO audit_action (code) VALUES ('build.cancel');
INSERT INTO audit_action (code) VALUES ('build.config.create');
INSERT INTO audit_action (code) VALUES ('build.config.delete');
INSERT INTO audit_action (code) VALUES ('build.config.update');
INSERT INTO audit_action (code) VALUES ('build.hook.clear');
INSERT INTO audit_action (code) VALUES ('build.hook.set');
INSERT INTO audit_action (code) VALUES ('build.release.cancel');
INSERT INTO audit_action (code) VALUES ('build.release.finish');
INSERT INTO audit_action (code) VALUES ('build.release.rollback');
INSERT INTO audit_action (code) VALUES ('build.release.start');
INSERT INTO audit_action (code) VALUES ('build.repository.create');
INSERT INTO audit_action (code) VALUES ('build.repository.delete');
INSERT INTO audit_action (code) VALUES ('build.run');
INSERT INTO audit_action (code) VALUES ('build.runner.register');
INSERT INTO audit_action (code) VALUES ('command.abort');
INSERT INTO audit_action (code) VALUES ('command.batch.cancel');
INSERT INTO audit_action (code) VALUES ('command.batch.dispatch');
INSERT INTO audit_action (code) VALUES ('command.dispatch');
INSERT INTO audit_action (code) VALUES ('command.rejected');
INSERT INTO audit_action (code) VALUES ('credential.rotate');
INSERT INTO audit_action (code) VALUES ('docker.container.pause');
INSERT INTO audit_action (code) VALUES ('docker.container.remove');
INSERT INTO audit_action (code) VALUES ('docker.container.restart');
INSERT INTO audit_action (code) VALUES ('docker.container.start');
INSERT INTO audit_action (code) VALUES ('docker.container.stop');
INSERT INTO audit_action (code) VALUES ('docker.container.unpause');
INSERT INTO audit_action (code) VALUES ('docker.exec');
INSERT INTO audit_action (code) VALUES ('docker.image.pull');
INSERT INTO audit_action (code) VALUES ('docker.image.remove');
INSERT INTO audit_action (code) VALUES ('docker.registry.create');
INSERT INTO audit_action (code) VALUES ('docker.registry.delete');
INSERT INTO audit_action (code) VALUES ('docker.swarm.init');
INSERT INTO audit_action (code) VALUES ('docker.swarm.join');
INSERT INTO audit_action (code) VALUES ('docker.swarm.leave');
INSERT INTO audit_action (code) VALUES ('docker.swarm.node.remove');
INSERT INTO audit_action (code) VALUES ('docker.swarm.node.update');
INSERT INTO audit_action (code) VALUES ('docker.swarm.service.create');
INSERT INTO audit_action (code) VALUES ('docker.swarm.service.image_update');
INSERT INTO audit_action (code) VALUES ('docker.swarm.service.remove');
INSERT INTO audit_action (code) VALUES ('docker.swarm.service.update');
INSERT INTO audit_action (code) VALUES ('enrollment.code.create');
INSERT INTO audit_action (code) VALUES ('file.capture');
INSERT INTO audit_action (code) VALUES ('file.chmod');
INSERT INTO audit_action (code) VALUES ('file.compress');
INSERT INTO audit_action (code) VALUES ('file.delete');
INSERT INTO audit_action (code) VALUES ('file.download');
INSERT INTO audit_action (code) VALUES ('file.extract');
INSERT INTO audit_action (code) VALUES ('file.mkdir');
INSERT INTO audit_action (code) VALUES ('file.pull.finish');
INSERT INTO audit_action (code) VALUES ('file.pull.reconcile');
INSERT INTO audit_action (code) VALUES ('file.pull.start');
INSERT INTO audit_action (code) VALUES ('file.push.finish');
INSERT INTO audit_action (code) VALUES ('file.push.reconcile');
INSERT INTO audit_action (code) VALUES ('file.push.start');
INSERT INTO audit_action (code) VALUES ('file.rename');
INSERT INTO audit_action (code) VALUES ('file.transfer.cancel');
INSERT INTO audit_action (code) VALUES ('file.upload');
INSERT INTO audit_action (code) VALUES ('file.write');
INSERT INTO audit_action (code) VALUES ('identity.bootstrap');
INSERT INTO audit_action (code) VALUES ('identity.invitation.accept');
INSERT INTO audit_action (code) VALUES ('identity.invitation.create');
INSERT INTO audit_action (code) VALUES ('identity.invitation.revoke');
INSERT INTO audit_action (code) VALUES ('identity.login');
INSERT INTO audit_action (code) VALUES ('identity.membership.grant');
INSERT INTO audit_action (code) VALUES ('identity.membership.revoke');
INSERT INTO audit_action (code) VALUES ('identity.mfa.disable');
INSERT INTO audit_action (code) VALUES ('identity.mfa.enroll');
INSERT INTO audit_action (code) VALUES ('identity.mfa.reset');
INSERT INTO audit_action (code) VALUES ('identity.oidc.bind');
INSERT INTO audit_action (code) VALUES ('identity.oidc.unbind');
INSERT INTO audit_action (code) VALUES ('identity.password.change');
INSERT INTO audit_action (code) VALUES ('identity.password.reset');
INSERT INTO audit_action (code) VALUES ('identity.session.evict');
INSERT INTO audit_action (code) VALUES ('identity.tenant.create');
INSERT INTO audit_action (code) VALUES ('identity.tenant.select');
INSERT INTO audit_action (code) VALUES ('identity.tenant.variable.delete');
INSERT INTO audit_action (code) VALUES ('identity.tenant.variable.set');
INSERT INTO audit_action (code) VALUES ('identity.user.create');
INSERT INTO audit_action (code) VALUES ('identity.user.disable');
INSERT INTO audit_action (code) VALUES ('identity.user.enable');
INSERT INTO audit_action (code) VALUES ('pipeline.agent.unreported');
INSERT INTO audit_action (code) VALUES ('pipeline.approve');
INSERT INTO audit_action (code) VALUES ('pipeline.cancel');
INSERT INTO audit_action (code) VALUES ('pipeline.chain.create');
INSERT INTO audit_action (code) VALUES ('pipeline.chain.delete');
INSERT INTO audit_action (code) VALUES ('pipeline.chain.dispatch');
INSERT INTO audit_action (code) VALUES ('pipeline.chain.fail');
INSERT INTO audit_action (code) VALUES ('pipeline.chain.fire');
INSERT INTO audit_action (code) VALUES ('pipeline.chain.skip');
INSERT INTO audit_action (code) VALUES ('pipeline.chain.update');
INSERT INTO audit_action (code) VALUES ('pipeline.copy');
INSERT INTO audit_action (code) VALUES ('pipeline.create');
INSERT INTO audit_action (code) VALUES ('pipeline.delete');
INSERT INTO audit_action (code) VALUES ('pipeline.export');
INSERT INTO audit_action (code) VALUES ('pipeline.grant.approve');
INSERT INTO audit_action (code) VALUES ('pipeline.grant.create');
INSERT INTO audit_action (code) VALUES ('pipeline.grant.expire');
INSERT INTO audit_action (code) VALUES ('pipeline.grant.read');
INSERT INTO audit_action (code) VALUES ('pipeline.grant.revoke');
INSERT INTO audit_action (code) VALUES ('pipeline.graph.upgrade');
INSERT INTO audit_action (code) VALUES ('pipeline.import');
INSERT INTO audit_action (code) VALUES ('pipeline.pause');
INSERT INTO audit_action (code) VALUES ('pipeline.queue.admit');
INSERT INTO audit_action (code) VALUES ('pipeline.queue.cancel');
INSERT INTO audit_action (code) VALUES ('pipeline.queue.expire');
INSERT INTO audit_action (code) VALUES ('pipeline.quota.update');
INSERT INTO audit_action (code) VALUES ('pipeline.rerun');
INSERT INTO audit_action (code) VALUES ('pipeline.resume');
INSERT INTO audit_action (code) VALUES ('pipeline.revision.restore');
INSERT INTO audit_action (code) VALUES ('pipeline.run');
INSERT INTO audit_action (code) VALUES ('pipeline.run.pause');
INSERT INTO audit_action (code) VALUES ('pipeline.run.resume');
INSERT INTO audit_action (code) VALUES ('pipeline.run.retry.stage');
INSERT INTO audit_action (code) VALUES ('pipeline.simulate');
INSERT INTO audit_action (code) VALUES ('pipeline.template.approve');
INSERT INTO audit_action (code) VALUES ('pipeline.template.create');
INSERT INTO audit_action (code) VALUES ('pipeline.template.delete');
INSERT INTO audit_action (code) VALUES ('pipeline.template.instantiate');
INSERT INTO audit_action (code) VALUES ('pipeline.template.revoke');
INSERT INTO audit_action (code) VALUES ('pipeline.template.share');
INSERT INTO audit_action (code) VALUES ('pipeline.template.update');
INSERT INTO audit_action (code) VALUES ('pipeline.trigger.create');
INSERT INTO audit_action (code) VALUES ('pipeline.trigger.delete');
INSERT INTO audit_action (code) VALUES ('pipeline.trigger.missed');
INSERT INTO audit_action (code) VALUES ('pipeline.trigger.update');
INSERT INTO audit_action (code) VALUES ('pipeline.update');
INSERT INTO audit_action (code) VALUES ('pipeline.validate');
INSERT INTO audit_action (code) VALUES ('platform.admin.grant');
INSERT INTO audit_action (code) VALUES ('platform.admin.revoke');
INSERT INTO audit_action (code) VALUES ('platform.tenant.status');
INSERT INTO audit_action (code) VALUES ('rbac.member.roles');
INSERT INTO audit_action (code) VALUES ('rbac.role.create');
INSERT INTO audit_action (code) VALUES ('rbac.role.delete');
INSERT INTO audit_action (code) VALUES ('rbac.role.update');
INSERT INTO audit_action (code) VALUES ('script.create');
INSERT INTO audit_action (code) VALUES ('script.delete');
INSERT INTO audit_action (code) VALUES ('script.run');
INSERT INTO audit_action (code) VALUES ('script.trigger');
INSERT INTO audit_action (code) VALUES ('script.update');
INSERT INTO audit_action (code) VALUES ('service.create');
INSERT INTO audit_action (code) VALUES ('service.delete');
INSERT INTO audit_action (code) VALUES ('service.logs.clear');
INSERT INTO audit_action (code) VALUES ('service.restart');
INSERT INTO audit_action (code) VALUES ('service.start');
INSERT INTO audit_action (code) VALUES ('service.stop');
INSERT INTO audit_action (code) VALUES ('service.update');
INSERT INTO audit_action (code) VALUES ('system.backup.create');
INSERT INTO audit_action (code) VALUES ('system.backup.delete');
INSERT INTO audit_action (code) VALUES ('system.backup.restore');
INSERT INTO audit_action (code) VALUES ('system.certificate.create');
INSERT INTO audit_action (code) VALUES ('system.certificate.delete');
INSERT INTO audit_action (code) VALUES ('system.config.update');
INSERT INTO audit_action (code) VALUES ('terminal.close');
INSERT INTO audit_action (code) VALUES ('terminal.open');
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('agents', 'PAGE', NULL, '#/agents', 'menu.agents', NULL, 1);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('agents.abort', 'BUTTON', 'agents', NULL, 'menu.agents.abort', 'ABORT_COMMAND', 13);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('agents.dispatch', 'BUTTON', 'agents', NULL, 'menu.agents.dispatch', 'DISPATCH_COMMAND', 12);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('agents.enroll', 'BUTTON', 'agents', NULL, 'menu.agents.enroll', 'CREATE_ENROLLMENT_CODE', 10);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('agents.revoke', 'BUTTON', 'agents', NULL, 'menu.agents.revoke', 'REVOKE_AGENT', 11);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('alerts', 'PAGE', NULL, '#/alerts', 'menu.alerts', NULL, 10);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('alerts.channel.write', 'BUTTON', 'alerts', NULL, 'menu.alerts.channel', 'MANAGE_ALERT_CHANNELS', 25);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('alerts.delivery.resend', 'BUTTON', 'alerts', NULL, 'menu.alerts.resend', 'MANAGE_ALERTS', 26);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('alerts.rule.write', 'BUTTON', 'alerts', NULL, 'menu.alerts.rule', 'MANAGE_ALERTS', 24);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('assets', 'PAGE', NULL, '#/assets', 'menu.assets', NULL, 2);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('assets.create', 'BUTTON', 'assets', NULL, 'menu.assets.create', 'MANAGE_ASSETS', 14);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('assets.files', 'BUTTON', 'assets', NULL, 'menu.assets.files', 'READ_FILES', 15);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('assets.terminal', 'BUTTON', 'assets', NULL, 'menu.assets.terminal', 'OPEN_TERMINAL', 16);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('audit', 'PAGE', NULL, '#/audit', 'menu.audit', NULL, 5);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('builds', 'PAGE', NULL, '#/builds', 'menu.builds', NULL, 4);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('builds.cancel', 'BUTTON', 'builds', NULL, 'menu.builds.cancel', 'MANAGE_BUILDS', 20);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('builds.create', 'BUTTON', 'builds', NULL, 'menu.builds.create', 'MANAGE_BUILDS', 18);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('builds.rollback', 'BUTTON', 'builds', NULL, 'menu.builds.rollback', 'MANAGE_RELEASE_ROLLBACK', 27);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('builds.run', 'BUTTON', 'builds', NULL, 'menu.builds.run', 'MANAGE_BUILDS', 19);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('home', 'PAGE', NULL, '#/home', 'menu.home', NULL, 0);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('me', 'PAGE', NULL, '#/me', 'menu.me', NULL, 9);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('org', 'PAGE', NULL, '#/org', 'menu.org', NULL, 8);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('org.invite', 'BUTTON', 'org', NULL, 'menu.org.invite', 'MANAGE_INVITATIONS', 22);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('org.roles', 'BUTTON', 'org', NULL, 'menu.org.roles', 'MANAGE_MEMBERSHIP', 23);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines', 'PAGE', NULL, '#/pipelines', 'menu.pipelines', NULL, 6);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.approve', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.approve', 'APPROVE_PIPELINES', 39);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.cancel', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.cancel', 'CANCEL_PIPELINES', 35);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.chains', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.chains', 'MANAGE_PIPELINE_CHAINS', 40);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.copy', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.copy', 'MANAGE_PIPELINES', 33);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.create', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.create', 'MANAGE_PIPELINES', 30);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.delete', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.delete', 'MANAGE_PIPELINES', 32);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.download', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.download', 'READ_PIPELINE_DETAILS', 37);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.edit', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.edit', 'MANAGE_PIPELINES', 31);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.grants', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.grants', 'MANAGE_PIPELINE_GRANTS', 41);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.logs', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.logs', 'READ_PIPELINE_DETAILS', 38);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.quota', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.quota', 'MANAGE_PIPELINE_QUOTA', 43);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.rerun', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.rerun', 'RUN_PIPELINES', 36);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.run', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.run', 'RUN_PIPELINES', 34);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('pipelines.templates', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.templates', 'MANAGE_PIPELINE_TEMPLATES', 42);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('registries', 'PAGE', NULL, '#/registries', 'menu.registries', NULL, 11);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('registries.create', 'BUTTON', 'registries', NULL, 'menu.registries.create', 'MANAGE_DOCKER_REGISTRY', 28);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('registries.delete', 'BUTTON', 'registries', NULL, 'menu.registries.delete', 'MANAGE_DOCKER_REGISTRY', 29);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('scripts', 'PAGE', NULL, '#/scripts', 'menu.scripts', NULL, 3);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('scripts.create', 'BUTTON', 'scripts', NULL, 'menu.scripts.create', 'MANAGE_SCRIPTS', 17);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('transfers.cancel', 'BUTTON', 'agents', NULL, 'menu.transfers.cancel', 'CANCEL_TRANSFER', 21);
INSERT INTO platform_role_template (id, slug, name_key, builtin, created_at_epoch_millis) VALUES ('00000000-0000-0000-0000-000000000001', 'owner', 'role.owner', true, 0);
INSERT INTO platform_role_template (id, slug, name_key, builtin, created_at_epoch_millis) VALUES ('00000000-0000-0000-0000-000000000002', 'operator', 'role.operator', true, 0);
INSERT INTO platform_role_template (id, slug, name_key, builtin, created_at_epoch_millis) VALUES ('00000000-0000-0000-0000-000000000003', 'observer', 'role.observer', true, 0);
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'ABORT_COMMAND');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'CANCEL_TRANSFER');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'COMMAND_ENVIRONMENT');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'CREATE_ENROLLMENT_CODE');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'CREATE_TENANT');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'DISPATCH_COMMAND');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'EVICT_SESSION');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_ASSETS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_BUILDS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_BUILD_REPOSITORY');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_DOCKER');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_DOCKER_REGISTRY');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_FILES');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_IDENTITIES');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_INVITATIONS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_MEMBERSHIP');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_PIPELINE_CHAINS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_PIPELINE_GRANTS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_PIPELINE_TEMPLATES');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_RELEASE_ROLLBACK');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_SCRIPTS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_USER_STATUS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'OPEN_TERMINAL');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'PROVISION_USER');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'PULL_FILE');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'PUSH_FILE');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'READ_AGENTS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'READ_ASSETS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'READ_AUDIT');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'READ_BUILDS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'READ_COMMANDS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'READ_DOCKER');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'READ_FILES');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'READ_MEMBERSHIP');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'READ_SCRIPTS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'READ_SESSIONS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'READ_TRANSFERS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'RESET_MEMBER_MFA');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'RESET_MEMBER_PASSWORD');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'REVOKE_AGENT');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'ABORT_COMMAND');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'CANCEL_TRANSFER');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'COMMAND_ENVIRONMENT');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'DISPATCH_COMMAND');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'MANAGE_BUILDS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'MANAGE_DOCKER');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'MANAGE_FILES');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'MANAGE_RELEASE_ROLLBACK');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'MANAGE_SCRIPTS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'OPEN_TERMINAL');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'PULL_FILE');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'PUSH_FILE');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'READ_AGENTS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'READ_ASSETS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'READ_AUDIT');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'READ_BUILDS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'READ_COMMANDS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'READ_DOCKER');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'READ_FILES');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'READ_SCRIPTS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'READ_TRANSFERS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000003', 'READ_AGENTS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000003', 'READ_ASSETS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000003', 'READ_AUDIT');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000003', 'READ_COMMANDS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000003', 'READ_SCRIPTS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000003', 'READ_TRANSFERS');
INSERT INTO pipeline_concurrency_policy (tenant_id, scope, scope_key, max_active_runs, max_active_stages, weight, version, updated_by, updated_at_epoch_millis) VALUES ('00000000-0000-0000-0000-000000000000', 'GLOBAL', '*', 500, 2000, 1, 1, 'system', 0);
INSERT INTO platform_admin_guard (id, version) VALUES (1, 0);
ALTER TABLE alert_event ADD CONSTRAINT fk_alert_event_rule FOREIGN KEY (tenant_id, rule_id) REFERENCES alert_rule (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE alert_rule_channel ADD CONSTRAINT fk_alert_rule_channel_channel FOREIGN KEY (tenant_id, channel_id) REFERENCES alert_channel (tenant_id, id);
ALTER TABLE alert_rule_channel ADD CONSTRAINT fk_alert_rule_channel_rule FOREIGN KEY (tenant_id, rule_id) REFERENCES alert_rule (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE alert_rule_owner ADD CONSTRAINT fk_alert_rule_owner_rule FOREIGN KEY (tenant_id, rule_id) REFERENCES alert_rule (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE alert_state ADD CONSTRAINT fk_alert_state_rule FOREIGN KEY (tenant_id, rule_id) REFERENCES alert_rule (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE app_membership ADD CONSTRAINT fk_app_membership_user FOREIGN KEY (user_id) REFERENCES app_user (id);
ALTER TABLE app_user_mfa ADD CONSTRAINT fk_app_user_mfa_user FOREIGN KEY (user_id) REFERENCES app_user (id);
ALTER TABLE app_user_oidc ADD CONSTRAINT fk_app_user_oidc_user FOREIGN KEY (user_id) REFERENCES app_user (id);
ALTER TABLE audit_event ADD CONSTRAINT fk_audit_event_action FOREIGN KEY (action) REFERENCES audit_action (code);
ALTER TABLE build_config ADD CONSTRAINT fk_build_config_repository FOREIGN KEY (tenant_id, repository_id) REFERENCES git_repository (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE build_hook ADD CONSTRAINT fk_build_hook_config FOREIGN KEY (tenant_id, config_id) REFERENCES build_config (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE build_release ADD CONSTRAINT fk_build_release_batch FOREIGN KEY (tenant_id, batch_id) REFERENCES build_release_batch (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE build_release ADD CONSTRAINT fk_build_release_run FOREIGN KEY (tenant_id, run_id) REFERENCES build_run (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE build_release_batch ADD CONSTRAINT fk_build_release_batch_run FOREIGN KEY (tenant_id, run_id) REFERENCES build_run (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE build_release_file ADD CONSTRAINT fk_build_release_file_batch FOREIGN KEY (tenant_id, batch_id) REFERENCES build_release_batch (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE build_release_file ADD CONSTRAINT fk_build_release_file_target FOREIGN KEY (tenant_id, target_id) REFERENCES build_release (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE build_release_rollback ADD CONSTRAINT fk_build_release_rollback_batch FOREIGN KEY (tenant_id, batch_id) REFERENCES build_release_batch (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE build_release_rollback_target ADD CONSTRAINT fk_build_release_rollback_target_release FOREIGN KEY (tenant_id, target_id) REFERENCES build_release (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE build_release_rollback_target ADD CONSTRAINT fk_build_release_rollback_target_rollback FOREIGN KEY (tenant_id, rollback_id) REFERENCES build_release_rollback (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE build_release_step ADD CONSTRAINT fk_build_release_step_batch FOREIGN KEY (tenant_id, batch_id) REFERENCES build_release_batch (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE build_release_step ADD CONSTRAINT fk_build_release_step_target FOREIGN KEY (tenant_id, target_id) REFERENCES build_release (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE build_run ADD CONSTRAINT fk_build_run_config FOREIGN KEY (tenant_id, config_id) REFERENCES build_config (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE build_schedule ADD CONSTRAINT fk_build_schedule_config FOREIGN KEY (tenant_id, config_id) REFERENCES build_config (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE command_batch_target ADD CONSTRAINT command_batch_target_fk FOREIGN KEY (batch_id) REFERENCES command_batch (id) ON DELETE CASCADE;
ALTER TABLE member_role ADD CONSTRAINT fk_member_role FOREIGN KEY (tenant_id, role_id) REFERENCES tenant_role (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE operator_session ADD CONSTRAINT fk_operator_session_user FOREIGN KEY (user_id) REFERENCES app_user (id);
ALTER TABLE pipeline_approval ADD CONSTRAINT fk_pipeline_approval_stage FOREIGN KEY (tenant_id, stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_approval_vote ADD CONSTRAINT fk_pipeline_approval_vote FOREIGN KEY (tenant_id, approval_id) REFERENCES pipeline_approval (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_artifact_index ADD CONSTRAINT fk_pipeline_artifact_run FOREIGN KEY (tenant_id, run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_artifact_index ADD CONSTRAINT fk_pipeline_artifact_stage FOREIGN KEY (tenant_id, stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_chain_event ADD CONSTRAINT fk_pipeline_chain_event_downstream FOREIGN KEY (tenant_id, downstream_run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE pipeline_chain_event ADD CONSTRAINT fk_pipeline_chain_event_trigger FOREIGN KEY (tenant_id, chain_trigger_id) REFERENCES pipeline_chain_trigger (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_chain_event ADD CONSTRAINT fk_pipeline_chain_event_upstream FOREIGN KEY (tenant_id, upstream_run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_cross_tenant_artifact_link ADD CONSTRAINT fk_pipeline_cross_tenant_artifact_child_run FOREIGN KEY (child_tenant_id, child_run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_cross_tenant_artifact_link ADD CONSTRAINT fk_pipeline_cross_tenant_artifact_child_stage FOREIGN KEY (child_tenant_id, child_stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_cross_tenant_artifact_link ADD CONSTRAINT fk_pipeline_cross_tenant_artifact_index FOREIGN KEY (child_tenant_id, artifact_index_id) REFERENCES pipeline_artifact_index (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_cross_tenant_artifact_link ADD CONSTRAINT fk_pipeline_cross_tenant_artifact_parent_run FOREIGN KEY (parent_tenant_id, parent_run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_cross_tenant_artifact_link ADD CONSTRAINT fk_pipeline_cross_tenant_artifact_parent_stage FOREIGN KEY (parent_tenant_id, parent_stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_cross_tenant_artifact_link ADD CONSTRAINT fk_pipeline_cross_tenant_artifact_run_link FOREIGN KEY (run_link_id) REFERENCES pipeline_cross_tenant_run_link (id) ON DELETE CASCADE;
ALTER TABLE pipeline_cross_tenant_run_link ADD CONSTRAINT fk_pipeline_cross_tenant_child_run FOREIGN KEY (child_tenant_id, child_run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_cross_tenant_run_link ADD CONSTRAINT fk_pipeline_cross_tenant_parent_run FOREIGN KEY (parent_tenant_id, parent_run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_cross_tenant_run_link ADD CONSTRAINT fk_pipeline_cross_tenant_parent_stage FOREIGN KEY (parent_tenant_id, parent_stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_definition_revision ADD CONSTRAINT fk_pipeline_revision_definition FOREIGN KEY (tenant_id, definition_id) REFERENCES pipeline_definition (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_notification_delivery ADD CONSTRAINT fk_pipeline_notification_stage FOREIGN KEY (tenant_id, stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_run ADD CONSTRAINT fk_pipeline_run_definition FOREIGN KEY (tenant_id, definition_id) REFERENCES pipeline_definition (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE pipeline_run ADD CONSTRAINT fk_pipeline_run_parent FOREIGN KEY (tenant_id, parent_run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE pipeline_run ADD CONSTRAINT fk_pipeline_run_parent_stage FOREIGN KEY (tenant_id, parent_stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE pipeline_run ADD CONSTRAINT fk_pipeline_run_root FOREIGN KEY (tenant_id, root_run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE pipeline_simulation ADD CONSTRAINT fk_pipeline_simulation_definition FOREIGN KEY (tenant_id, definition_id) REFERENCES pipeline_definition (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_stage_definition ADD CONSTRAINT fk_pipeline_stage_definition FOREIGN KEY (tenant_id, definition_id) REFERENCES pipeline_definition (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE pipeline_stage_log_chunk ADD CONSTRAINT fk_pipeline_log_run FOREIGN KEY (tenant_id, run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_stage_log_chunk ADD CONSTRAINT fk_pipeline_log_stage FOREIGN KEY (tenant_id, stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_stage_retry_request ADD CONSTRAINT fk_pipeline_stage_retry_run FOREIGN KEY (tenant_id, run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_stage_retry_request ADD CONSTRAINT fk_pipeline_stage_retry_stage FOREIGN KEY (tenant_id, stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_stage_run ADD CONSTRAINT fk_pipeline_stage_aggregate FOREIGN KEY (tenant_id, aggregate_stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE pipeline_stage_run ADD CONSTRAINT fk_pipeline_stage_parent FOREIGN KEY (tenant_id, parent_stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE pipeline_stage_run ADD CONSTRAINT fk_pipeline_stage_run FOREIGN KEY (tenant_id, run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_stage_run ADD CONSTRAINT fk_pipeline_stage_run_definition FOREIGN KEY (tenant_id, stage_definition_id) REFERENCES pipeline_stage_definition (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE pipeline_stage_upstream_artifact ADD CONSTRAINT fk_pipeline_upstream_artifact FOREIGN KEY (tenant_id, artifact_index_id) REFERENCES pipeline_artifact_index (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_stage_upstream_artifact ADD CONSTRAINT fk_pipeline_upstream_run FOREIGN KEY (tenant_id, run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_stage_upstream_artifact ADD CONSTRAINT fk_pipeline_upstream_source FOREIGN KEY (tenant_id, upstream_stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_stage_upstream_artifact ADD CONSTRAINT fk_pipeline_upstream_stage FOREIGN KEY (tenant_id, stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_subrun_event ADD CONSTRAINT fk_pipeline_subrun_event_child FOREIGN KEY (tenant_id, sub_run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_subrun_event ADD CONSTRAINT fk_pipeline_subrun_event_parent FOREIGN KEY (tenant_id, parent_run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_subrun_event ADD CONSTRAINT fk_pipeline_subrun_event_stage FOREIGN KEY (tenant_id, parent_stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_template_share ADD CONSTRAINT fk_pipeline_template_share_template FOREIGN KEY (tenant_id, template_id) REFERENCES pipeline_template (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_trigger ADD CONSTRAINT fk_pipeline_trigger_definition FOREIGN KEY (tenant_id, definition_id) REFERENCES pipeline_definition (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_trigger_request ADD CONSTRAINT fk_pipeline_trigger_request FOREIGN KEY (tenant_id, trigger_id) REFERENCES pipeline_trigger (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE platform_role_template_action ADD CONSTRAINT fk_platform_template_action FOREIGN KEY (template_id) REFERENCES platform_role_template (id) ON DELETE CASCADE;
ALTER TABLE SPRING_SESSION_ATTRIBUTES ADD CONSTRAINT SPRING_SESSION_ATTRIBUTES_FK FOREIGN KEY (SESSION_PRIMARY_ID) REFERENCES SPRING_SESSION (PRIMARY_ID) ON DELETE CASCADE;
ALTER TABLE tenant_role_action ADD CONSTRAINT fk_tenant_role_action FOREIGN KEY (tenant_id, role_id) REFERENCES tenant_role (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE tenant_role_menu ADD CONSTRAINT fk_tenant_role_menu FOREIGN KEY (tenant_id, role_id) REFERENCES tenant_role (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE tenant_role_menu ADD CONSTRAINT fk_tenant_role_menu_item FOREIGN KEY (menu_code) REFERENCES menu_item (code) ON DELETE RESTRICT;
ALTER TABLE tenant_role_scope ADD CONSTRAINT fk_tenant_role_scope FOREIGN KEY (tenant_id, role_id) REFERENCES tenant_role (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE tenant_role_scope_resource ADD CONSTRAINT fk_tenant_role_scope_resource FOREIGN KEY (tenant_id, role_id, resource_type) REFERENCES tenant_role_scope (tenant_id, role_id, resource_type) ON DELETE CASCADE;

-- V153: cross-tenant invite codes. The plaintext code is never stored: token_hash is the SHA-256 hex of
-- it, unique so a presented code resolves to at most one row and an accidental second issue of the same
-- 256-bit value is impossible in practice.

CREATE TABLE cross_tenant_invite (
    id VARCHAR(36) NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    invite_type VARCHAR(16) NOT NULL,
    issuer_tenant_id VARCHAR(36) NOT NULL,
    issuer_user_id VARCHAR(64) NOT NULL,
    resource_id VARCHAR(36) NOT NULL,
    offered_side VARCHAR(16) NULL,
    max_uses INTEGER NOT NULL DEFAULT 1,
    used_count INTEGER NOT NULL DEFAULT 0,
    expires_at_epoch_millis BIGINT NOT NULL,
    revoked_at_epoch_millis BIGINT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uq_cross_tenant_invite_token UNIQUE (token_hash),
    CONSTRAINT ck_cross_tenant_invite_type CHECK (invite_type IN ('GRANT','TEMPLATE_SHARE')),
    CONSTRAINT ck_cross_tenant_invite_side
        CHECK (offered_side IS NULL OR offered_side IN ('UPSTREAM','DOWNSTREAM')),
    CONSTRAINT ck_cross_tenant_invite_uses
        CHECK (max_uses >= 1 AND used_count >= 0 AND used_count <= max_uses)
);

CREATE INDEX idx_cross_tenant_invite_issuer ON cross_tenant_invite (issuer_tenant_id);

-- V154: platform-curated AI catalogs and tenant-owned keys/preferences.
DROP TABLE IF EXISTS ai_tenant_model CASCADE;
DROP TABLE IF EXISTS ai_provider_credential CASCADE;
DROP TABLE IF EXISTS ai_model CASCADE;
DROP TABLE IF EXISTS ai_provider CASCADE;
CREATE TABLE ai_provider (
  id varchar(36) NOT NULL,
  provider_code varchar(64) NOT NULL,
  name varchar(128) NOT NULL,
  logo_key varchar(200) DEFAULT NULL,
  base_url varchar(500) NOT NULL,
  capabilities text NOT NULL,
  sort_order integer NOT NULL DEFAULT 0,
  enabled boolean NOT NULL DEFAULT TRUE,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uq_ai_provider_code UNIQUE (provider_code)
);
CREATE INDEX idx_ai_provider_enabled_sort ON ai_provider (enabled,sort_order);
CREATE TABLE ai_model (
  id varchar(36) NOT NULL,
  provider_id varchar(36) NOT NULL,
  model_type varchar(16) NOT NULL,
  model_name varchar(200) NOT NULL,
  display_name varchar(200) NOT NULL,
  default_params text NOT NULL,
  ext_data text NOT NULL,
  sort_order integer NOT NULL DEFAULT 0,
  enabled boolean NOT NULL DEFAULT TRUE,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uq_ai_model_name UNIQUE (provider_id,model_type,model_name),
  CONSTRAINT ck_ai_model_type CHECK (model_type IN ('CHAT','EMBEDDING')),
  CONSTRAINT fk_ai_model_provider FOREIGN KEY (provider_id) REFERENCES ai_provider (id) ON DELETE RESTRICT
);
CREATE INDEX idx_ai_model_provider ON ai_model (provider_id,sort_order);
CREATE INDEX idx_ai_model_type_enabled ON ai_model (model_type,enabled);
CREATE TABLE ai_provider_credential (
  tenant_id varchar(36) NOT NULL,
  provider_id varchar(36) NOT NULL,
  sealed_value text NOT NULL,
  key_version integer NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,provider_id),
  CONSTRAINT fk_ai_credential_provider FOREIGN KEY (provider_id) REFERENCES ai_provider (id) ON DELETE RESTRICT
);
CREATE INDEX idx_ai_credential_provider ON ai_provider_credential (provider_id);
CREATE TABLE ai_tenant_model (
  tenant_id varchar(36) NOT NULL,
  model_id varchar(36) NOT NULL,
  enabled boolean NOT NULL DEFAULT FALSE,
  is_default boolean NOT NULL DEFAULT FALSE,
  default_type varchar(16) DEFAULT NULL,
  params_override text NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id,model_id),
  CONSTRAINT uq_ai_tenant_default_type UNIQUE (tenant_id,default_type),
  CONSTRAINT ck_ai_tenant_default CHECK ((is_default = FALSE AND default_type IS NULL) OR (is_default = TRUE AND default_type IN ('CHAT','EMBEDDING'))),
  CONSTRAINT fk_ai_tenant_model FOREIGN KEY (model_id) REFERENCES ai_model (id) ON DELETE RESTRICT
);
CREATE INDEX idx_ai_tenant_model_model ON ai_tenant_model (model_id);
CREATE INDEX idx_ai_tenant_model_enabled ON ai_tenant_model (tenant_id,enabled);

INSERT INTO audit_action (code) VALUES ('ai.provider.create'), ('ai.provider.update'), ('ai.provider.delete'), ('ai.model.create'), ('ai.model.update'), ('ai.model.delete'), ('ai.credential.put'), ('ai.credential.delete'), ('ai.provider.check'), ('ai.model.preference');
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('ai', 'PAGE', NULL, '#/ai', 'menu.ai', NULL, 12);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('ai.provider.write', 'BUTTON', 'ai', NULL, 'menu.ai.provider.write', 'MANAGE_AI_PROVIDERS', 44);
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES ('ai.tenant_model.write', 'BUTTON', 'ai', NULL, 'menu.ai.tenantModel.write', 'MANAGE_TENANT_AI_MODELS', 45);
INSERT INTO platform_role_template_action (template_id, action) VALUES
  ('00000000-0000-0000-0000-000000000001', 'USE_AI_CHAT'),
  ('00000000-0000-0000-0000-000000000001', 'MANAGE_TENANT_AI_MODELS'),
  ('00000000-0000-0000-0000-000000000002', 'USE_AI_CHAT'),
  ('00000000-0000-0000-0000-000000000003', 'USE_AI_CHAT');
INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id,id,'USE_AI_CHAT' FROM tenant_role WHERE slug IN ('owner','operator','observer');
INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id,id,'MANAGE_TENANT_AI_MODELS' FROM tenant_role WHERE slug = 'owner';
INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id,id,'ai' FROM tenant_role;
INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id,id,'ai.tenant_model.write' FROM tenant_role WHERE slug = 'owner';
