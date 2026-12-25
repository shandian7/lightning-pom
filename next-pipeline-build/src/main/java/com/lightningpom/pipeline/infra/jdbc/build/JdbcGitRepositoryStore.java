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
package com.lightningpom.pipeline.infra.jdbc.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildRepositoryInUseException;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.build.GitRepositoryTakenException;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import com.lightningpom.platform.infra.jdbc.ScopeSql;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The repository rows. The secret is the envelope the cipher produced; this adapter never sees a plaintext
 * credential and never writes one. Since V91 a row names its protocol: the git columns stay what they were,
 * and an SVN row fills the {@code svn_*} set instead. The shape CHECK in the migration is the final say.
 */
public class JdbcGitRepositoryStore implements GitRepositoryStore {

    private static final String COLUMNS =
            "tenant_id, id, kind, url, username, secret_ciphertext, key_version, svn_url, svn_username,"
                    + " svn_secret_ciphertext, svn_key_version, svn_trust_anchor, svn_depth, created_by,"
                    + " created_at_epoch_millis";

    private static final String INSERT =
            "INSERT INTO git_repository (" + COLUMNS + ")" + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_ALL =
            "SELECT " + COLUMNS + " FROM git_repository WHERE tenant_id = ? ORDER BY kind, url, svn_url";

    @Override
    public PageResult<GitRepository> page(TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        ScopeSql scoped = ScopeSql.of(scope, callerId, "id", "created_by");
        String predicate = " FROM git_repository WHERE tenant_id = ? AND " + scoped.sql();
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.addAll(scoped.args());
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT " + COLUMNS + predicate + " ORDER BY kind, url, svn_url LIMIT ? OFFSET ?",
                MAPPER,
                request,
                args);
    }

    private static final String SELECT_ONE =
            "SELECT " + COLUMNS + " FROM git_repository WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_BY_URL =
            "SELECT " + COLUMNS + " FROM git_repository WHERE tenant_id = ? AND kind = 'GIT' AND url = ?";

    private static final String DELETE = "DELETE FROM git_repository WHERE tenant_id = ? AND id = ?";

    private final JdbcTemplate jdbc;

    public JdbcGitRepositoryStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<GitRepository> list(TenantId tenant) {
        return jdbc.query(SELECT_ALL, MAPPER, tenant.toString());
    }

    @Override
    public Optional<GitRepository> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<GitRepository> findByUrl(TenantId tenant, String url) {
        return jdbc.query(SELECT_BY_URL, MAPPER, tenant.toString(), url).stream()
                .findFirst();
    }

    @Override
    public void create(GitRepository repository) {
        try {
            jdbc.update(
                    INSERT,
                    repository.tenant().toString(),
                    repository.id().toString(),
                    repository.kind().name(),
                    repository.url(),
                    repository.username(),
                    ciphertext(repository.secret()),
                    keyVersion(repository.secret()),
                    repository.svnUrl(),
                    repository.svnUsername(),
                    ciphertext(repository.svnSecret()),
                    keyVersion(repository.svnSecret()),
                    repository.svnTrustAnchor(),
                    repository.svnDepth(),
                    repository.createdBy(),
                    repository.createdAt().toEpochMilli());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnUrl(e)) {
                throw new GitRepositoryTakenException(
                        "a repository for url " + repository.displayUrl() + " already exists in this tenant");
            }
            throw e;
        }
    }

    /**
     * The engine holds the reference since V50, so this delete is the layer that turns its refusal into the
     * words the use case speaks: a configuration the operator must re-point or delete first. The use-case
     * check in front of this call answers the calm path; this one answers the race, where a configuration
     * landed between the check and the delete and only the key saw it.
     */
    @Override
    public boolean delete(TenantId tenant, UUID id) {
        try {
            return jdbc.update(DELETE, tenant.toString(), id.toString()) > 0;
        } catch (DataAccessException e) {
            if (ConstraintViolations.isForeignKeyViolationOnRepository(e)) {
                throw new BuildRepositoryInUseException(
                        "a build configuration still points at this repository; delete or re-point it first");
            }
            throw e;
        }
    }

    private static String ciphertext(SealedSecret secret) {
        return secret == null ? null : secret.ciphertext();
    }

    private static Integer keyVersion(SealedSecret secret) {
        return secret == null ? null : secret.keyVersion();
    }

    private static SealedSecret sealed(ResultSet rs, String cipherColumn, String versionColumn) throws SQLException {
        String ciphertext = rs.getString(cipherColumn);
        if (ciphertext == null) {
            return null;
        }
        return new SealedSecret(ciphertext, rs.getInt(versionColumn));
    }

    private static final RowMapper<GitRepository> MAPPER = (rs, _) -> {
        RepositoryKind kind = RepositoryKind.valueOf(rs.getString("kind"));
        SealedSecret secret = sealed(rs, "secret_ciphertext", "key_version");
        SealedSecret svnSecret = sealed(rs, "svn_secret_ciphertext", "svn_key_version");
        return new GitRepository(
                UUID.fromString(rs.getString("id")),
                TenantId.parse(rs.getString("tenant_id")),
                kind,
                rs.getString("url"),
                rs.getString("username"),
                secret,
                rs.getString("svn_url"),
                rs.getString("svn_username"),
                svnSecret,
                rs.getString("svn_trust_anchor"),
                rs.getString("svn_depth"),
                rs.getString("created_by"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")));
    };
}
