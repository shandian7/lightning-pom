package com.lightningpom.ai.infra.jdbc.mcp;

import com.lightningpom.core.mcp.McpConfirmationStore;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The spent-token memory on JDBC.
 *
 * <p>The two operations are one INSERT and one conditional DELETE. {@link #consume} does not read first: the
 * DELETE's row count is the verdict, so two confirmations racing on one token serialize on the row and exactly
 * one of them sees 1. Expired rows are swept on {@link #remember} rather than by a scheduled job, which keeps
 * the table bounded by the confirmation TTL without giving the cleanup its own lease to lose.
 */
public class JdbcMcpConfirmationStore implements McpConfirmationStore {

    private static final String REMEMBER = "INSERT INTO mcp_confirmation (jti, expires_at_epoch_millis) VALUES (?, ?)";

    private static final String CONSUME = "DELETE FROM mcp_confirmation WHERE jti = ? AND expires_at_epoch_millis > ?";

    private static final String SWEEP = "DELETE FROM mcp_confirmation WHERE expires_at_epoch_millis <= ?";

    private final JdbcTemplate jdbc;

    public JdbcMcpConfirmationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean remember(String tokenId, Instant expiresAt, Instant now) {
        jdbc.update(SWEEP, now.toEpochMilli());
        return jdbc.update(REMEMBER, tokenId, expiresAt.toEpochMilli()) == 1;
    }

    @Override
    public boolean consume(String tokenId, Instant now) {
        return jdbc.update(CONSUME, tokenId, now.toEpochMilli()) == 1;
    }
}
