package com.lightningpom.platform.infra.jdbc.identity.rbac;

import com.lightningpom.core.TenantId;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** The one write lock shared by legacy membership, dynamic roles and account-status changes. */
public final class TenantRbacLock {

    private static final String ENSURE =
            "INSERT INTO tenant_rbac_lock (tenant_id, version) SELECT ?, 0 WHERE NOT EXISTS ("
                    + "SELECT 1 FROM tenant_rbac_lock WHERE tenant_id = ?)";
    private static final String LOCK = "UPDATE tenant_rbac_lock SET version = version + 1 WHERE tenant_id = ?";

    private TenantRbacLock() {}

    public static void lock(JdbcTemplate jdbc, TenantId tenant) {
        String id = tenant.toString();
        try {
            jdbc.update(ENSURE, id, id);
        } catch (DataAccessException raced) {
            boolean expected = ConstraintViolations.isUniqueViolationOn(raced, "tenant_rbac_lock", "tenant_id")
                    || ConstraintViolations.isUniqueViolationOn(raced, "tenant_rbac_lock", "primary");
            if (!expected) {
                throw raced;
            }
        }
        if (jdbc.update(LOCK, id) == 0) {
            throw new IllegalStateException("tenant " + tenant + " has no RBAC lock row");
        }
    }
}
