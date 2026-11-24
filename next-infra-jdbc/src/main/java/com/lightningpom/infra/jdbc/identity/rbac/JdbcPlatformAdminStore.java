package com.lightningpom.infra.jdbc.identity.rbac;

import com.lightningpom.core.security.PlatformAdminAlreadyExistsException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.PlatformAdminUserNotFoundException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;

/** The platform administrator table; no tenant column exists on this list by design. */
public class JdbcPlatformAdminStore implements PlatformAdminStore {

    private static final String EXISTS = "SELECT COUNT(*) FROM platform_admin WHERE user_id = ?";
    private static final String USER_EXISTS = "SELECT COUNT(*) FROM app_user WHERE id = ?";
    private static final String LIST = "SELECT user_id FROM platform_admin ORDER BY user_id";
    private static final String COUNT = "SELECT COUNT(*) FROM platform_admin";
    private static final String INSERT =
            "INSERT INTO platform_admin (user_id, created_at_epoch_millis, created_by) VALUES (?, ?, ?)";
    private static final String DELETE = "DELETE FROM platform_admin WHERE user_id = ?";

    private final JdbcTemplate jdbc;

    public JdbcPlatformAdminStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean exists(UUID userId) {
        Integer count = jdbc.queryForObject(EXISTS, Integer.class, userId.toString());
        return count != null && count > 0;
    }

    private boolean userExists(UUID userId) {
        Integer count = jdbc.queryForObject(USER_EXISTS, Integer.class, userId.toString());
        return count != null && count > 0;
    }

    @Override
    public List<UUID> list() {
        List<UUID> out = new ArrayList<>();
        for (String id : jdbc.queryForList(LIST, String.class)) {
            out.add(UUID.fromString(id));
        }
        return List.copyOf(out);
    }

    @Override
    public int count() {
        Integer count = jdbc.queryForObject(COUNT, Integer.class);
        return count == null ? 0 : count;
    }

    @Override
    public void grant(UUID userId, String actor, Instant now) {
        if (!userExists(userId)) {
            throw new PlatformAdminUserNotFoundException("no account with id " + userId);
        }
        if (exists(userId)) {
            throw new PlatformAdminAlreadyExistsException("account " + userId + " is already a platform administrator");
        }
        try {
            jdbc.update(INSERT, userId.toString(), now.toEpochMilli(), actor);
        } catch (DuplicateKeyException | UncategorizedSQLException raced) {
            throw new PlatformAdminAlreadyExistsException("account " + userId + " is already a platform administrator");
        }
    }

    @Override
    public void revoke(UUID userId) {
        jdbc.update(DELETE, userId.toString());
    }
}
