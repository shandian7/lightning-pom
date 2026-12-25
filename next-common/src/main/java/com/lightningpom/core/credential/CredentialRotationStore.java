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
package com.lightningpom.core.credential;

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.Map;

/**
 * The raw secret rows across the credential tables, and the counts by key version.
 *
 * <p>This port exists because rotation is one transaction across those tables, not a set of independent
 * updates: a half-rotated set would leave some rows openable only by the old key while the active key has
 * moved on. The use case owns the open/re-seal decision; this port only reads and writes the ciphertext and
 * version.
 *
 * <p>The set is every table whose ciphertext is opened by {@code CredentialKeyring}. A table that starts
 * sealing values joins this set in the same slice that introduces it - otherwise the first rotation leaves
 * rows behind that no key in the ring can open once the old version is dropped. A GIT repository row and an
 * SVN repository row are two handles in the same table because their columns are mutually exclusive.
 */
public interface CredentialRotationStore {

    /** Which table and column family a row came from. */
    String ASSET = "asset";

    String DOCKER_REGISTRY = "docker_registry";

    /** A GIT-kind repository row: {@code secret_ciphertext} / {@code key_version}. */
    String GIT_REPOSITORY = "git_repository";

    /**
     * An SVN-kind repository row in the same table: {@code svn_secret_ciphertext} / {@code svn_key_version}.
     * It is a separate handle because the two shapes are mutually exclusive and the UPDATE has to name the
     * matching columns; counting-wise both belong to {@link VersionCounts#gitRepository()}.
     */
    String GIT_REPOSITORY_SVN = "git_repository_svn";

    String BUILD_HOOK = "build_hook";
    String ALERT_CHANNEL = "alert_channel";

    /** The tenant's sealed environment variables: addressed by name rather than by a minted id. */
    String TENANT_VARIABLE = "tenant_variable";

    /** Signed pipeline webhook secrets. */
    String PIPELINE_TRIGGER = "pipeline_trigger";

    /** Encrypted header JSON on an outbound MCP server. */
    String MCP_SERVER = "mcp_server";

    /**
     * One row that holds a ciphertext.
     *
     * <p>{@code handle} is how the row is addressed inside its own table: the minted id for the five tables
     * that have one, the variable name for {@code tenant_variable}. It is text rather than a UUID on purpose -
     * this port needs to name a row, not to assume every table mints ids, and a surrogate id column added only
     * to satisfy this type would be a second identity that nothing else in the codebase uses.
     */
    record SecretRow(String table, TenantId tenant, String handle, String ciphertext, int keyVersion) {}

    /** How many rows still name each version, split by table. {@code gitRepository} counts GIT and SVN rows. */
    record VersionCounts(
            int asset,
            int dockerRegistry,
            int gitRepository,
            int buildHook,
            int alertChannel,
            int tenantVariable,
            int pipelineTrigger,
            int mcpServer) {

        /** Source-compatible shape for callers written before MCP server headers joined rotation. */
        public VersionCounts(
                int asset,
                int dockerRegistry,
                int gitRepository,
                int buildHook,
                int alertChannel,
                int tenantVariable,
                int pipelineTrigger) {
            this(asset, dockerRegistry, gitRepository, buildHook, alertChannel, tenantVariable, pipelineTrigger, 0);
        }

        public int total() {
            return asset
                    + dockerRegistry
                    + gitRepository
                    + buildHook
                    + alertChannel
                    + tenantVariable
                    + pipelineTrigger
                    + mcpServer;
        }
    }

    /**
     * Takes the platform rotation guard's row lock, serialising rotations across every instance of the
     * delivery.
     *
     * <p>Call it as the first statement inside the caller's unit of work. The row lock is held until that
     * transaction commits, so a second rotation blocks here and then reads the first one's counts instead of
     * passing the same expected-version check twice - the race that two identical re-seals are the visible
     * symptom of. A missing guard row is a deployment fault, not a refusal: nothing can safely rotate.
     */
    void lock();

    List<SecretRow> secretRows();

    /** Replaces one row's ciphertext and version. The table name is one of the six constants above. */
    void replace(String table, TenantId tenant, String handle, String ciphertext, int keyVersion);

    Map<Integer, VersionCounts> countsByVersion();
}
