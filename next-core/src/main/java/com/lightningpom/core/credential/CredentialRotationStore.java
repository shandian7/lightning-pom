package com.lightningpom.core.credential;

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.Map;

/**
 * The raw secret rows across the six credential tables, and the counts by key version.
 *
 * <p>This port exists because rotation is one transaction across six tables, not six independent updates: a
 * half-rotated set would leave some rows openable only by the old key while the active key has moved on. The
 * use case owns the open/re-seal decision; this port only reads and writes the ciphertext and version.
 *
 * <p>The set is every table whose ciphertext is opened by {@code CredentialKeyring}. A table that starts
 * sealing values joins this set in the same slice that introduces it - otherwise the first rotation leaves
 * rows behind that no key in the ring can open once the old version is dropped.
 */
public interface CredentialRotationStore {

    /** Which table a row came from: {@code asset}, {@code docker_registry}, {@code git_repository}, {@code build_hook}, {@code alert_channel}, {@code tenant_variable}. */
    String ASSET = "asset";

    String DOCKER_REGISTRY = "docker_registry";
    String GIT_REPOSITORY = "git_repository";
    String BUILD_HOOK = "build_hook";
    String ALERT_CHANNEL = "alert_channel";

    /** The tenant's sealed environment variables (M15-5): addressed by name rather than by a minted id. */
    String TENANT_VARIABLE = "tenant_variable";

    /** Signed pipeline webhook secrets. */
    String PIPELINE_TRIGGER = "pipeline_trigger";

    /**
     * One row that holds a ciphertext.
     *
     * <p>{@code handle} is how the row is addressed inside its own table: the minted id for the five tables
     * that have one, the variable name for {@code tenant_variable}. It is text rather than a UUID on purpose -
     * this port needs to name a row, not to assume every table mints ids, and a surrogate id column added only
     * to satisfy this type would be a second identity that nothing else in the codebase uses.
     */
    record SecretRow(String table, TenantId tenant, String handle, String ciphertext, int keyVersion) {}

    /** How many rows still name each version, split by table. */
    record VersionCounts(
            int asset,
            int dockerRegistry,
            int gitRepository,
            int buildHook,
            int alertChannel,
            int tenantVariable,
            int pipelineTrigger) {
        public int total() {
            return asset + dockerRegistry + gitRepository + buildHook + alertChannel + tenantVariable + pipelineTrigger;
        }
    }

    List<SecretRow> secretRows();

    /** Replaces one row's ciphertext and version. The table name is one of the six constants above. */
    void replace(String table, TenantId tenant, String handle, String ciphertext, int keyVersion);

    Map<Integer, VersionCounts> countsByVersion();
}
