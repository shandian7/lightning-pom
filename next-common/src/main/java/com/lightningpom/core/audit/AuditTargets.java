package com.lightningpom.core.audit;

/**
 * The shape of the chain's {@code target} column - the only other field an operator can filter by.
 *
 * <p>These prefixes are not presentation. A shipped read parses one of them back into an identifier:
 * {@code ListFormerTenantMembersUseCase} takes the text after {@link #USER} and turns it into a user id, so a
 * writer that rewords its prefix does not fail anything - it quietly removes people from that list. Before
 * this class existed, that one prefix was spelled once privately by that reader and <b>seven</b> more times as
 * inline literals by the writers, and no test compared the two. Naming it in one place is what makes "the
 * reader and the writers agree" something the build can check.
 *
 * <p>The seven is a count, so it carries its recipe: {@code git grep -c '"user/' <this class's commit>^ --
 * next-core/src/main} reads eight files, one of which is the reader. {@code T41} re-counted it after an
 * earlier version of this paragraph said six, which was the kind of number nobody had re-read.
 *
 * <p><b>One prefix, two id spaces - stated because it is true today and nobody should infer otherwise.</b>
 * Membership and password events carry {@code user/<user id>}; account-lifecycle events
 * ({@code identity.user.create}, {@code identity.bootstrap}) carry {@code user/<login name>}, which is what
 * those events can name before an id exists for a reader to hold. The former-members read filters on the
 * action as well as the prefix, so the difference does not confuse it; the own-trail read binds one action to
 * one id space, in both directions - a lifecycle row is the caller's only when it carries the caller's login-name
 * address, every other row only when it carries the caller's id address ({@code T139} caught the attacker side of
 * the collision, {@code T140} the victim side) - and a login name whose shape is a canonical account id is refused
 * at creation ({@code AccountPolicy}). The naming rule is the second lock; the binding is the first, and it lives
 * in the read, not in a convention. A reader that matched the bare string across both spaces <em>would</em> let
 * either side of the collision read a row that belongs to somebody else; a reader that filters on the prefix alone
 * <em>would</em> get two kinds of value under one key.
 */
public final class AuditTargets {

    /** A machine on the roster, followed by its agent id. */
    public static final String AGENT = "agent/";

    /** A machine's <em>name</em> as its owner spelled it, used where no agent id exists yet. */
    public static final String AGENT_NAME = "agent-name/";

    /** An account, followed by a user id or - for account-lifecycle events - a login name. */
    public static final String USER = "user/";

    /** One transfer, followed by its id; the same id the ledger row carries. */
    public static final String FILE = "file/";

    /** One SSH asset, followed by its id. */
    public static final String ASSET = "asset/";

    /** The script library (roadmap M3): one target per script id. */
    public static final String SCRIPT = "script/";

    /** One tenant variable, followed by its name; the name is the row's whole identity (M15-5). */
    public static final String TENANT_VARIABLE = "tenant-variable/";

    /** One private registry, followed by its host; the host is the handle the tenant knows it by. */
    public static final String REGISTRY = "registry/";

    /** One platform AI provider catalog row. */
    public static final String AI_PROVIDER = "ai-provider/";

    /** One platform AI model catalog row. */
    public static final String AI_MODEL = "ai-model/";

    /** A tenant's credential for one provider; the provider id follows the prefix. */
    public static final String AI_CREDENTIAL = "ai-credential/";

    /** One tenant-owned outbound MCP server. */
    public static final String MCP_SERVER = "mcp-server/";

    /** One notification channel, followed by its id; a name can be edited, the id cannot. */
    public static final String ALERT_CHANNEL = "alert-channel/";

    /** One alert rule, followed by its id. */
    public static final String ALERT_RULE = "alert-rule/";

    /** One delivery attempt row, followed by its id. */
    public static final String ALERT_DELIVERY = "alert-delivery/";

    /** One git repository (roadmap M7), followed by its url; the url is the handle the tenant knows it by. */
    public static final String REPOSITORY = "repository/";

    /** One build configuration (roadmap M7), followed by its id. */
    public static final String CONFIG = "config/";

    /** One build run (roadmap M7-5), followed by its id; the run, not the configuration it built. */
    public static final String RUN = "run/";

    /** One release attempt (roadmap M7-8), followed by its id; it names the run in its detail. */
    public static final String RELEASE = "release/";

    /** One reusable pipeline definition, followed by its id. */
    public static final String PIPELINE = "pipeline/";

    /** One pipeline run, followed by its id. */
    public static final String PIPELINE_RUN = "pipeline-run/";

    /** One same-tenant pipeline chain edge, followed by its id. */
    public static final String PIPELINE_CHAIN = "pipeline-chain/";

    /** One durable pipeline chain dispatch event, followed by its id. */
    public static final String PIPELINE_CHAIN_EVENT = "pipeline-chain-event/";

    /** Cross-tenant pipeline grant mirror rows; both tenants audit the same grant id. */
    public static final String PIPELINE_GRANT = "pipeline-grant/";

    /** One tenant-local pipeline template, followed by its id. */
    public static final String PIPELINE_TEMPLATE = "pipeline-template/";

    /** One cross-tenant template share, followed by its id; both tenants audit the same share id. */
    public static final String PIPELINE_TEMPLATE_SHARE = "pipeline-template-share/";

    public static final String PIPELINE_QUEUE = "pipeline-queue/";

    public static final String PIPELINE_CONCURRENCY_POLICY = "pipeline-concurrency-policy/";

    /** One tenant role (D1), followed by its role id. */
    public static final String ROLE = "role/";

    /** The tenant itself, with no suffix: the row's own tenant column already says which. */
    public static final String TENANT = "tenant";

    /** The platform-wide credential keyring, which is not a tenant row. */
    public static final String PLATFORM = "platform";

    /** One batch of script runs, followed by its id. */
    public static final String COMMAND_BATCH = "command-batch/";

    /** One upgrade precheck, followed by its id. */
    public static final String SYSTEM_UPGRADE = "system-upgrade/";

    /** One platform certificate, followed by its id. */
    public static final String SYSTEM_CERTIFICATE = "system-certificate/";

    /** The platform's typed settings, with no suffix. */
    public static final String SYSTEM_CONFIG = "system-config";

    /** One platform backup, followed by its id. */
    public static final String SYSTEM_BACKUP = "system-backup/";

    /** This session's own history: sign-in and tenant switch, neither of which names an object. */
    public static final String SESSION = "session";

    /** One session named by its public id; used when somebody else ends it. */
    public static final String SESSION_ID = "session/";

    /** One constant service (roadmap M14), followed by its id; a name can be edited, the id cannot. */
    public static final String SERVICE = "service/";

    private AuditTargets() {}
}
