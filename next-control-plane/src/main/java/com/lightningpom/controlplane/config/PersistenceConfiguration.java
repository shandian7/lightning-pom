package com.lightningpom.controlplane.config;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.ai.AiCatalogStore;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.alert.AlertDeliveryStore;
import com.lightningpom.core.alert.AlertLeaseStore;
import com.lightningpom.core.alert.AlertRuleStore;
import com.lightningpom.core.alert.AlertStateStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.BuildHookStore;
import com.lightningpom.core.build.BuildReleaseFileStore;
import com.lightningpom.core.build.BuildReleaseRollbackStore;
import com.lightningpom.core.build.BuildReleaseStepStore;
import com.lightningpom.core.build.BuildReleaseStore;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.BuildScheduleStore;
import com.lightningpom.core.build.BuildTriggerStore;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.command.CommandBatchStore;
import com.lightningpom.core.command.CommandRunStore;
import com.lightningpom.core.credential.CredentialRotationStore;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.identity.AccountInvitationStore;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.SessionAccountStateStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.kb.KbStore;
import com.lightningpom.core.mcp.McpClientStore;
import com.lightningpom.core.mcp.McpConfirmationStore;
import com.lightningpom.core.mcp.McpServerStore;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.MetricHistoryStore;
import com.lightningpom.core.port.OidcIdentityStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptRunStore;
import com.lightningpom.core.script.ScriptStore;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.RbacBootstrapStore;
import com.lightningpom.core.security.ResourceDirectory;
import com.lightningpom.core.security.RoleStore;
import com.lightningpom.core.security.RoleWriteStore;
import com.lightningpom.core.service.ServiceDefinitionStore;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.core.system.PlatformDatabase;
import com.lightningpom.core.system.SystemBackupStore;
import com.lightningpom.core.system.SystemCertificateStore;
import com.lightningpom.core.system.SystemSettingsStore;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UsageStatsStore;
import com.lightningpom.core.terminal.TerminalTicketStore;
import com.lightningpom.core.variable.TenantVariableStore;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.infra.jdbc.FlywayMigrator;
import com.lightningpom.infra.jdbc.abort.JdbcCommandAbortStore;
import com.lightningpom.infra.jdbc.abort.JdbcRunningCommandStore;
import com.lightningpom.infra.jdbc.agent.JdbcAgentStore;
import com.lightningpom.infra.jdbc.ai.JdbcAiCatalogStore;
import com.lightningpom.infra.jdbc.alert.JdbcAlertChannelStore;
import com.lightningpom.infra.jdbc.alert.JdbcAlertDeliveryStore;
import com.lightningpom.infra.jdbc.alert.JdbcAlertLeaseStore;
import com.lightningpom.infra.jdbc.alert.JdbcAlertRuleStore;
import com.lightningpom.infra.jdbc.alert.JdbcAlertStateStore;
import com.lightningpom.infra.jdbc.asset.JdbcAssetStore;
import com.lightningpom.infra.jdbc.audit.JdbcAuditRecorder;
import com.lightningpom.infra.jdbc.build.JdbcBuildConfigStore;
import com.lightningpom.infra.jdbc.build.JdbcBuildHookStore;
import com.lightningpom.infra.jdbc.build.JdbcBuildReleaseFileStore;
import com.lightningpom.infra.jdbc.build.JdbcBuildReleaseRollbackStore;
import com.lightningpom.infra.jdbc.build.JdbcBuildReleaseStepStore;
import com.lightningpom.infra.jdbc.build.JdbcBuildReleaseStore;
import com.lightningpom.infra.jdbc.build.JdbcBuildRunStore;
import com.lightningpom.infra.jdbc.build.JdbcBuildScheduleStore;
import com.lightningpom.infra.jdbc.build.JdbcBuildTriggerStore;
import com.lightningpom.infra.jdbc.build.JdbcGitRepositoryStore;
import com.lightningpom.infra.jdbc.command.JdbcCommandBatchStore;
import com.lightningpom.infra.jdbc.command.JdbcCommandRunStore;
import com.lightningpom.infra.jdbc.credential.JdbcCredentialRotationStore;
import com.lightningpom.infra.jdbc.docker.JdbcDockerRegistryStore;
import com.lightningpom.infra.jdbc.enroll.JdbcEnrollmentCodeStore;
import com.lightningpom.infra.jdbc.identity.JdbcAccountInvitationStore;
import com.lightningpom.infra.jdbc.identity.JdbcMfaStore;
import com.lightningpom.infra.jdbc.identity.JdbcOidcIdentityStore;
import com.lightningpom.infra.jdbc.identity.JdbcOperatorSessionRegistry;
import com.lightningpom.infra.jdbc.identity.JdbcSessionAccountStateStore;
import com.lightningpom.infra.jdbc.identity.JdbcTenantStore;
import com.lightningpom.infra.jdbc.identity.JdbcUserStore;
import com.lightningpom.infra.jdbc.identity.rbac.JdbcPermissionResolver;
import com.lightningpom.infra.jdbc.identity.rbac.JdbcPlatformAdminStore;
import com.lightningpom.infra.jdbc.identity.rbac.JdbcRbacBootstrapStore;
import com.lightningpom.infra.jdbc.identity.rbac.JdbcResourceDirectory;
import com.lightningpom.infra.jdbc.identity.rbac.JdbcRoleStore;
import com.lightningpom.infra.jdbc.identity.rbac.JdbcRoleWriteStore;
import com.lightningpom.infra.jdbc.kb.JdbcKbStore;
import com.lightningpom.infra.jdbc.mcp.JdbcMcpClientStore;
import com.lightningpom.infra.jdbc.mcp.JdbcMcpConfirmationStore;
import com.lightningpom.infra.jdbc.mcp.JdbcMcpServerStore;
import com.lightningpom.infra.jdbc.observation.JdbcMetricHistoryStore;
import com.lightningpom.infra.jdbc.script.JdbcScriptRunStore;
import com.lightningpom.infra.jdbc.script.JdbcScriptStore;
import com.lightningpom.infra.jdbc.script.JdbcScriptTriggerStore;
import com.lightningpom.infra.jdbc.service.JdbcServiceDefinitionStore;
import com.lightningpom.infra.jdbc.service.JdbcServiceRuntimeStore;
import com.lightningpom.infra.jdbc.system.JdbcPlatformDatabase;
import com.lightningpom.infra.jdbc.system.JdbcSystemBackupStore;
import com.lightningpom.infra.jdbc.system.JdbcSystemCertificateStore;
import com.lightningpom.infra.jdbc.system.JdbcSystemSettingsStore;
import com.lightningpom.infra.jdbc.system.JdbcUpgradeJobStore;
import com.lightningpom.infra.jdbc.system.JdbcUsageStatsStore;
import com.lightningpom.infra.jdbc.terminal.JdbcTerminalTicketStore;
import com.lightningpom.infra.jdbc.transfer.JdbcTransferLedger;
import com.lightningpom.infra.jdbc.tx.RetryingUnitOfWork;
import com.lightningpom.infra.jdbc.tx.SpringUnitOfWork;
import com.lightningpom.infra.jdbc.variable.JdbcTenantVariableStore;
import java.util.HashSet;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The stores and the transactional ground they stand on: every adapter that reads or writes a row,
 * the migration that makes the rows possible, and the retry wrapper that decides what a collision
 * between two writers means.
 */
@Configuration(proxyBeanMethods = false)
public class PersistenceConfiguration {

    /**
     * Runs the migrations through whichever connection this deployment reserved for them.
     *
     * <p>The second connection is how a deployment keeps {@code db/deploy/mysql-privileges.sql}'s promise:
     * that file gives the runtime account row DML and nothing else, so the account Flyway migrates as cannot
     * be the account the application serves requests as. A blank URL keeps the single-connection default,
     * which is what standalone and any one-account deployment use. When the URL is set the credentials are
     * required - see {@link #migrationsThrough} for why the fallback has to be an error rather than the main
     * account.
     */
    @Bean
    FlywayMigrator flywayMigrator(
            DataSource dataSource,
            @Value("${lightningpom.db.migration.url:}") String migrationUrl,
            @Value("${lightningpom.db.migration.username:}") String migrationUsername,
            @Value("${lightningpom.db.migration.password:}") String migrationPassword) {
        return new FlywayMigrator(migrationsThrough(dataSource, migrationUrl, migrationUsername, migrationPassword));
    }

    /**
     * The connection Flyway runs on: the main one unless this deployment named a separate one.
     *
     * <p>A migration URL with no username is refused at startup instead of falling back. The fallback would
     * connect with no user - and a JDBC driver then presents the operating system's login name, which is the
     * misleading {@code Access denied for user '...' (using password: NO)} behind Flyway's unrelated "cannot
     * read database metadata" message - or, worse, with the runtime account's credentials inherited from the
     * main datasource, which is the exact arrangement the two-account split exists to end.
     */
    static DataSource migrationsThrough(DataSource main, String url, String username, String password) {
        if (url == null || url.isBlank()) {
            return main;
        }
        if (username == null || username.isBlank()) {
            throw new IllegalStateException("lightningpom.db.migration.url is set but "
                    + "lightningpom.db.migration.username is empty; the migration connection never falls back to the "
                    + "main datasource, because that is how the schema gets migrated as the runtime account");
        }
        return new DriverManagerDataSource(url, username, password == null ? "" : password);
    }

    /**
     * {@code migrated} is not read here on purpose: it exists so the container cannot hand a
     * {@code JdbcTemplate} to a store before the schema is in place. Removing the parameter would
     * make table creation a race against first use.
     */
    @Bean
    JdbcTemplate jdbcTemplate(DataSource dataSource, FlywayMigrator migrated) {
        return new JdbcTemplate(dataSource);
    }

    /**
     * Detected once from the connection rather than from a property that could disagree with the JDBC
     * URL. Three things in this codebase legitimately vary by database: which migration scripts to run,
     * which upsert/lock spellings the stores use, and how an identifier like {@code last_value} is quoted.
     */
    @Bean
    DatabaseVendor databaseVendor(DataSource dataSource) {
        return DatabaseVendor.of(dataSource);
    }

    @Bean
    UserStore userStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcUserStore(jdbc, transactionManager);
    }

    /**
     * The second-factor registrations. Global like {@code app_user}: the factor belongs to the person, and login
     * reads it before a tenant is chosen.
     */
    @Bean
    MfaStore mfaStore(JdbcTemplate jdbc) {
        return new JdbcMfaStore(jdbc);
    }

    /**
     * The external identities bound to local accounts. Global for the same reason as {@code app_user}: an OIDC
     * sign-in resolves a person before a tenant is chosen, and the binding is a fact about the person rather than
     * about where they happen to work.
     */
    @Bean
    OidcIdentityStore oidcIdentityStore(JdbcTemplate jdbc) {
        return new JdbcOidcIdentityStore(jdbc);
    }

    /**
     * The session registry is shared in both deliveries: standalone has one instance and one SQLite file, and
     * a cluster needs the rows visible to every instance for an eviction to reach the one holding the session.
     * The cluster delivery shares the session itself too - {@code application-cluster.yml} selects Spring
     * Session JDBC, backed by migration V45 - so the row and the session it describes are both readable from
     * every instance, and a load balancer no longer needs affinity.
     */
    @Bean
    SessionRegistry sessionRegistry(JdbcTemplate jdbc) {
        return new JdbcOperatorSessionRegistry(jdbc);
    }

    /**
     * The request-level gates' single read: the live session row joined with the account's rotation flag and its
     * second-factor registration. It is a port of its own rather than a method on the registry or the user store
     * because it answers three questions together and its readers are the one filter and the two guards behind
     * it - see {@code OperatorSessionFilter} for why one statement replaced the three reads.
     */
    @Bean
    SessionAccountStateStore sessionAccountStateStore(JdbcTemplate jdbc) {
        return new JdbcSessionAccountStateStore(jdbc);
    }

    /**
     * The tenant registry, same JDBC store for both deliveries. It was a table with no writer until a
     * deployment needed a second tenant; see {@code CreateTenantUseCase} for why that has to exist before
     * membership and selection mean anything.
     */
    @Bean
    TenantStore tenantStore(JdbcTemplate jdbc) {
        return new JdbcTenantStore(jdbc);
    }

    @Bean
    EnrollmentCodeStore enrollmentCodeStore(JdbcTemplate jdbc) {
        return new JdbcEnrollmentCodeStore(jdbc);
    }

    /**
     * Pending invitations. Shared in both deliveries for the same reason as every other store: they are rows
     * about this deployment's own state, and the accepting request is anonymous, so there is no per-instance
     * copy that could disagree with another instance's.
     */
    @Bean
    AccountInvitationStore accountInvitationStore(JdbcTemplate jdbc) {
        return new JdbcAccountInvitationStore(jdbc);
    }

    @Bean
    AgentStore agentStore(JdbcTemplate jdbc) {
        return new JdbcAgentStore(jdbc);
    }

    @Bean
    ScriptStore scriptStore(JdbcTemplate jdbc) {
        return new JdbcScriptStore(jdbc);
    }

    @Bean
    ScriptRunStore scriptRunStore(JdbcTemplate jdbc) {
        return new JdbcScriptRunStore(jdbc);
    }

    /**
     * The public doors into stored scripts (M15-4). Shared in both deliveries for the same reason as the
     * library itself: a token minted on one instance has to be redeemable on the next request, whichever
     * instance serves it.
     */
    @Bean
    ScriptTriggerStore scriptTriggerStore(JdbcTemplate jdbc) {
        return new JdbcScriptTriggerStore(jdbc);
    }

    /** The tenant-wide variable set (M15-5); shared for the same reason every other row store is. */
    @Bean
    TenantVariableStore tenantVariableStore(JdbcTemplate jdbc) {
        return new JdbcTenantVariableStore(jdbc);
    }

    @Bean
    AssetStore assetStore(JdbcTemplate jdbc) {
        return new JdbcAssetStore(jdbc);
    }

    @Bean
    DockerRegistryStore dockerRegistryStore(JdbcTemplate jdbc) {
        return new JdbcDockerRegistryStore(jdbc);
    }

    @Bean
    McpClientStore mcpClientStore(JdbcTemplate jdbc) {
        return new JdbcMcpClientStore(jdbc);
    }

    @Bean
    McpServerStore mcpServerStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        return new JdbcMcpServerStore(jdbc, transactions);
    }

    @Bean
    KbStore kbStore(JdbcTemplate jdbc, TransactionTemplate transactions, DatabaseVendor vendor) {
        return new JdbcKbStore(jdbc, transactions, vendor);
    }

    @Bean
    AiCatalogStore aiCatalogStore(JdbcTemplate jdbc) {
        return new JdbcAiCatalogStore(jdbc);
    }

    @Bean
    AlertChannelStore alertChannelStore(JdbcTemplate jdbc) {
        return new JdbcAlertChannelStore(jdbc);
    }

    @Bean
    AlertRuleStore alertRuleStore(JdbcTemplate jdbc) {
        return new JdbcAlertRuleStore(jdbc);
    }

    @Bean
    AlertStateStore alertStateStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new JdbcAlertStateStore(jdbc, vendor);
    }

    @Bean
    AlertLeaseStore alertLeaseStore(JdbcTemplate jdbc) {
        return new JdbcAlertLeaseStore(jdbc);
    }

    @Bean
    AlertDeliveryStore alertDeliveryStore(JdbcTemplate jdbc) {
        return new JdbcAlertDeliveryStore(jdbc);
    }

    @Bean
    SystemBackupStore systemBackupStore(JdbcTemplate jdbc) {
        return new JdbcSystemBackupStore(jdbc);
    }

    @Bean
    SystemCertificateStore systemCertificateStore(JdbcTemplate jdbc) {
        return new JdbcSystemCertificateStore(jdbc);
    }

    @Bean
    SystemSettingsStore systemSettingsStore(JdbcTemplate jdbc) {
        return new JdbcSystemSettingsStore(jdbc);
    }

    @Bean
    UpgradeJobStore upgradeJobStore(JdbcTemplate jdbc) {
        return new JdbcUpgradeJobStore(jdbc);
    }

    @Bean
    UsageStatsStore usageStatsStore(JdbcTemplate jdbc) {
        return new JdbcUsageStatsStore(jdbc);
    }

    @Bean
    PlatformDatabase platformDatabase(JdbcTemplate jdbc) {
        return new JdbcPlatformDatabase(jdbc);
    }

    @Bean
    GitRepositoryStore gitRepositoryStore(JdbcTemplate jdbc) {
        return new JdbcGitRepositoryStore(jdbc);
    }

    @Bean
    BuildConfigStore buildConfigStore(JdbcTemplate jdbc) {
        return new JdbcBuildConfigStore(jdbc);
    }

    @Bean
    ResourceDirectory resourceDirectory(JdbcTemplate jdbc) {
        return new JdbcResourceDirectory(jdbc);
    }

    @Bean
    RoleStore roleStore(JdbcTemplate jdbc) {
        return new JdbcRoleStore(jdbc);
    }

    @Bean
    PlatformAdminStore platformAdminStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcPlatformAdminStore(jdbc, transactionManager);
    }

    @Bean
    RoleWriteStore roleWriteStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcRoleWriteStore(jdbc, transactionManager);
    }

    @Bean
    PermissionResolver permissionResolver(JdbcTemplate jdbc, Environment environment) {
        JdbcPermissionResolver delegate = new JdbcPermissionResolver(jdbc);
        if (Boolean.parseBoolean(environment.getProperty("lightningpom.pipeline.enabled", "true"))) {
            return delegate;
        }
        return new PermissionResolver() {
            @Override
            public PermissionSnapshot resolve(TenantId tenant, String userId) {
                PermissionSnapshot snapshot = delegate.resolve(tenant, userId);
                Set<Action> actions = new HashSet<>(snapshot.actions());
                actions.remove(Action.READ_PIPELINES);
                actions.remove(Action.READ_PIPELINE_DETAILS);
                actions.remove(Action.MANAGE_PIPELINES);
                // The remaining pipeline actions have no menu of their own, so removing the page hides the
                // buttons but not the API. Close the server-side surface too: a flag that only hides a tab
                // is not a flag.
                actions.remove(Action.RUN_PIPELINES);
                actions.remove(Action.CANCEL_PIPELINES);
                actions.remove(Action.APPROVE_PIPELINES);
                actions.remove(Action.MANAGE_PIPELINE_TRIGGERS);
                actions.remove(Action.MANAGE_PIPELINE_CHAINS);
                actions.remove(Action.MANAGE_PIPELINE_GRANTS);
                actions.remove(Action.MANAGE_PIPELINE_TEMPLATES);
                actions.remove(Action.MANAGE_PIPELINE_QUOTA);
                Set<String> menus = new HashSet<>(snapshot.menus());
                Set<String> buttons = new HashSet<>(snapshot.buttons());
                menus.remove("pipelines");
                buttons.removeIf(code -> code.startsWith("pipelines."));
                return new PermissionSnapshot(
                        actions, menus, buttons, snapshot.scopes(), snapshot.platformAdmin(), snapshot.roles());
            }

            @Override
            public boolean isManaged(TenantId tenant, String userId) {
                return delegate.isManaged(tenant, userId);
            }
        };
    }

    @Bean
    RbacBootstrapStore rbacBootstrapStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcRbacBootstrapStore(jdbc, transactionManager);
    }

    @Bean
    BuildScheduleStore buildScheduleStore(JdbcTemplate jdbc) {
        return new JdbcBuildScheduleStore(jdbc);
    }

    @Bean
    BuildHookStore buildHookStore(JdbcTemplate jdbc) {
        return new JdbcBuildHookStore(jdbc);
    }

    /** The bearer-token build trigger's rows (P2#17). */
    @Bean
    BuildTriggerStore buildTriggerStore(JdbcTemplate jdbc) {
        return new JdbcBuildTriggerStore(jdbc);
    }

    @Bean
    BuildRunStore buildRunStore(JdbcTemplate jdbc) {
        return new JdbcBuildRunStore(jdbc);
    }

    @Bean
    CommandRunStore commandRunStore(JdbcTemplate jdbc) {
        return new JdbcCommandRunStore(jdbc);
    }

    @Bean
    CommandBatchStore commandBatchStore(JdbcTemplate jdbc) {
        return new JdbcCommandBatchStore(jdbc);
    }

    @Bean
    CredentialRotationStore credentialRotationStore(JdbcTemplate jdbc) {
        return new JdbcCredentialRotationStore(jdbc);
    }

    @Bean
    McpConfirmationStore mcpConfirmationStore(JdbcTemplate jdbc) {
        return new JdbcMcpConfirmationStore(jdbc);
    }

    @Bean
    BuildReleaseStore buildReleaseStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        return new JdbcBuildReleaseStore(jdbc, transactions);
    }

    /**
     * Raw machine metric samples (M13a-1). The rollup table has no writer yet; its slice adds the aggregation
     * to this port's implementation rather than a second store.
     */
    @Bean
    MetricHistoryStore metricHistoryStore(JdbcTemplate jdbc, DatabaseVendor vendor, TransactionTemplate transactions) {
        return new JdbcMetricHistoryStore(jdbc, vendor, transactions);
    }

    @Bean
    BuildReleaseStepStore buildReleaseStepStore(JdbcTemplate jdbc) {
        return new JdbcBuildReleaseStepStore(jdbc);
    }

    /**
     * The captured files of a release: what it changed on each machine and where the old content is kept.
     */
    @Bean
    BuildReleaseFileStore buildReleaseFileStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        return new JdbcBuildReleaseFileStore(jdbc, transactions);
    }

    /** The rollback rows: one row per operator's attempt to take a release's files back. */
    @Bean
    BuildReleaseRollbackStore buildReleaseRollbackStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        return new JdbcBuildReleaseRollbackStore(jdbc, transactions);
    }

    @Bean
    TerminalTicketStore terminalTicketStore(JdbcTemplate jdbc) {
        return new JdbcTerminalTicketStore(jdbc);
    }

    /** The constant-service definitions (M14): the control plane's truth, and what the reconcile re-delivers. */
    @Bean
    ServiceDefinitionStore serviceDefinitionStore(JdbcTemplate jdbc) {
        return new JdbcServiceDefinitionStore(jdbc);
    }

    /** The runtime mirror: what an agent last reported, replaced wholesale by each report. */
    @Bean
    ServiceRuntimeStore serviceRuntimeStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new JdbcServiceRuntimeStore(jdbc, vendor);
    }

    @Bean
    AuditRecorder auditRecorder(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new JdbcAuditRecorder(jdbc, vendor);
    }

    /**
     * The retry wrapper is not decoration: two operators appending to one tenant's audit chain collide
     * on the sequence number, and the loser used to surface as a failed request after its command had
     * already run on the machine. Measured on MySQL with eight writers on one tenant.
     */
    @Bean
    UnitOfWork unitOfWork(PlatformTransactionManager transactionManager) {
        return new RetryingUnitOfWork(new SpringUnitOfWork(transactionManager));
    }

    /**
     * The clustered delivery's ledger is shared because the question it answers is shared: an operator
     * asking "is anything moving to that machine" should get the same answer at either instance. What the
     * shared rows do <em>not</em> buy is the ability to resume a transfer from here — the session belongs
     * to whichever instance holds the socket, and the cancel path says so rather than pretending.
     *
     * <p>The standalone default is registered by {@code next-infra-standalone}, a module this build does
     * not ship, so an in-memory ledger cannot be wired into a cluster by accident.
     */
    @Bean
    @Profile("cluster")
    TransferLedger jdbcTransferLedger(JdbcTemplate jdbc) {
        return new JdbcTransferLedger(jdbc);
    }

    /**
     * Filed instructions are shared for the same reason transfer rows are: the instance that answers an
     * operator is not the one that holds the session. Nothing here pretends the row is a delivery - the
     * agent session's heartbeat consumer reads it and sends the frame; this bean only makes that decision
     * visible to every instance.
     */
    @Bean
    @Profile("cluster")
    CommandAbortStore jdbcCommandAbortStore(JdbcTemplate jdbc) {
        return new JdbcCommandAbortStore(jdbc);
    }

    /**
     * The mirror exists so a second instance can answer the question the holding instance is the only one able
     * to ask. Reading it from the shared table is the whole delivery of that promise; the standalone default is
     * registered by a module this build does not ship, so a cluster cannot pick it up by accident.
     */
    @Bean
    @Profile("cluster")
    RunningCommandStore jdbcRunningCommandStore(JdbcTemplate jdbc) {
        return new JdbcRunningCommandStore(jdbc);
    }
}
