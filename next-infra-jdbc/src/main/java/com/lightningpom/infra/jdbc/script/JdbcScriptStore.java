package com.lightningpom.infra.jdbc.script;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.script.Script;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptNameTakenException;
import com.lightningpom.core.script.ScriptStore;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.infra.jdbc.ConstraintViolations;
import com.lightningpom.infra.jdbc.PagedQuery;
import com.lightningpom.infra.jdbc.ScopeSql;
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
 * The script library on both engines. The update names the snapshot it read in its WHERE, so two operators
 * editing one script cannot silently overwrite each other — the same optimistic shape the asset registry
 * uses, and the reason {@code update} answers a boolean rather than throwing. The row's {@code revision}
 * counter is part of that WHERE for the same-millisecond case the timestamp alone cannot settle.
 */
public class JdbcScriptStore implements ScriptStore {

    private static final String COLUMNS =
            "tenant_id, id, name, description, body, kind, default_args, created_at_epoch_millis, created_by,"
                    + " updated_at_epoch_millis, updated_by";

    private static final String INSERT =
            "INSERT INTO script (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_ONE = "SELECT " + COLUMNS + " FROM script WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_BY_NAME = "SELECT " + COLUMNS + " FROM script WHERE tenant_id = ? AND name = ?";

    private static final String SELECT_ALL = "SELECT " + COLUMNS + " FROM script WHERE tenant_id = ? ORDER BY name";

    @Override
    public PageResult<Script> page(
            TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
        ScopeSql scoped = ScopeSql.of(scope, callerId, "id", "created_by");
        String predicate = " FROM script WHERE tenant_id = ? AND " + scoped.sql();
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.addAll(scoped.args());
        if (query != null && !query.isBlank()) {
            predicate += " AND name LIKE ?";
            args.add("%" + query.trim() + "%");
        }
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT " + COLUMNS + predicate + " ORDER BY name LIMIT ? OFFSET ?",
                MAPPER,
                request,
                args);
    }

    /**
     * The revision behind the snapshot {@code expectedUpdatedAt} names. The timestamp alone is not a version:
     * two writes that land inside one millisecond store the same value, so the second one's update would still
     * match after the first. This read is where that snapshot gets the per-row counter that tells the two
     * writes apart.
     */
    private static final String SELECT_REVISION =
            "SELECT revision FROM script WHERE tenant_id = ? AND id = ? AND updated_at_epoch_millis = ?";

    private static final String UPDATE = "UPDATE script SET name = ?, description = ?, body = ?, kind = ?,"
            + " default_args = ?, updated_at_epoch_millis = ?, updated_by = ?, revision = revision + 1"
            + " WHERE tenant_id = ? AND id = ? AND updated_at_epoch_millis = ? AND revision = ?";

    private static final String DELETE = "DELETE FROM script WHERE tenant_id = ? AND id = ?";

    private static final RowMapper<Script> MAPPER = JdbcScriptStore::map;

    private final JdbcTemplate jdbc;

    public JdbcScriptStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Script> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<Script> findByName(TenantId tenant, String name) {
        return jdbc.query(SELECT_BY_NAME, MAPPER, tenant.toString(), name).stream()
                .findFirst();
    }

    @Override
    public void create(Script script) {
        try {
            jdbc.update(
                    INSERT,
                    script.tenant().toString(),
                    script.id().toString(),
                    script.name(),
                    script.description(),
                    script.body(),
                    script.kind().name(),
                    script.defaultArgs(),
                    script.createdAt().toEpochMilli(),
                    script.createdBy(),
                    script.updatedAt().toEpochMilli(),
                    script.updatedBy());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnName(e)) {
                throw new ScriptNameTakenException(
                        "a script named " + script.name() + " already exists in this" + " tenant");
            }
            throw e;
        }
    }

    @Override
    public boolean update(Script script, Instant expectedUpdatedAt) {
        long expectedMillis = expectedUpdatedAt.toEpochMilli();
        List<Long> revisions = jdbc.query(
                SELECT_REVISION,
                (resultSet, _) -> resultSet.getLong(1),
                script.tenant().toString(),
                script.id().toString(),
                expectedMillis);
        if (revisions.isEmpty()) {
            // The row the caller read no longer carries that snapshot: the same "someone else wrote first"
            // answer the timestamp predicate used to give on its own.
            return false;
        }
        long expectedRevision = revisions.getFirst();
        // The write keeps the caller's time unless that would leave the stored timestamp equal to the snapshot
        // it replaces. That equality is the defect this column exists for: the next writer compares against a
        // value the winning write did not move, so it matches and the first edit is lost. Advancing by one
        // millisecond keeps every successful write's token strictly newer than the one it replaced, which is
        // what makes the same-millisecond race decidable.
        long updatedMillis = Math.max(script.updatedAt().toEpochMilli(), expectedMillis + 1);
        try {
            // revision is the second half of the same check: a write that lands between the read above and this
            // statement changes the counter, so this update matches no row and reports the conflict instead.
            return jdbc.update(
                            UPDATE,
                            script.name(),
                            script.description(),
                            script.body(),
                            script.kind().name(),
                            script.defaultArgs(),
                            updatedMillis,
                            script.updatedBy(),
                            script.tenant().toString(),
                            script.id().toString(),
                            expectedMillis,
                            expectedRevision)
                    > 0;
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnName(e)) {
                throw new ScriptNameTakenException(
                        "a script named " + script.name() + " already exists in this" + " tenant");
            }
            throw e;
        }
    }

    @Override
    public boolean delete(TenantId tenant, UUID id) {
        return jdbc.update(DELETE, tenant.toString(), id.toString()) > 0;
    }

    private static Script map(ResultSet rs, int row) throws SQLException {
        return new Script(
                UUID.fromString(rs.getString("id")),
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("body"),
                rs.getString("default_args"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                rs.getString("created_by"),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")),
                rs.getString("updated_by"),
                ScriptKind.valueOf(rs.getString("kind")));
    }
}
