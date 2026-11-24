package com.lightningpom.infra.jdbc.throttle;

import com.lightningpom.core.port.LoginThrottle;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The clustered throttle: counters in the shared database, because several control-plane instances have
 * to agree about whether an address has spent its attempts.
 *
 * <p>Storing this in the database also means a rolling restart does not hand the guesser a reset
 * counter, which the in-memory implementation knowingly accepts.
 *
 * <p><b>The fleet-wide sweep is throttled, because it runs on the unauthenticated path.</b> Every failed
 * attempt pays for this adapter once; a sweep keyed only on the timestamp would make that price a scan
 * across every guessed name on every failure - work that grows with the attack it exists to bound. The
 * index V41 gave the sweep keeps one sweep cheap, and the counter keeps the sweeps rare: one every
 * {@link #SWEEP_EVERY} failures bounds the table at that many rows of litter per window instead of zero,
 * which is the honest trade - the per-key prune still answers the keys somebody keeps trying.
 *
 * <p>The three writes of one failure are one transaction: a failure that half-landed would either count
 * without its own prune or prune rows it never wrote, and each autocommit on the failure path was two
 * extra durable writes the caller's error response paid for.
 */
public class JdbcLoginThrottle implements LoginThrottle {

    private static final String INSERT_FAILURE =
            "INSERT INTO login_failure (throttle_key, failed_at_epoch_millis) VALUES (?, ?)";

    private static final String DELETE_EXPIRED =
            "DELETE FROM login_failure WHERE throttle_key = ? AND failed_at_epoch_millis < ?";

    /**
     * The global half of the prune. The per-key statement only ever touches rows this address is about to
     * extend, so an unauthenticated guesser spraying random login names would otherwise grow the table
     * without limit - the cheapest possible way to make the control plane carry an attacker's disk, on a
     * table nobody reads until a real login asks about a real key.
     */
    private static final String DELETE_EXPIRED_ANYWHERE = "DELETE FROM login_failure WHERE failed_at_epoch_millis < ?";

    private static final String COUNT_WINDOW =
            "SELECT COUNT(*) FROM login_failure WHERE throttle_key = ? AND failed_at_epoch_millis >= ?";

    private static final String DELETE_KEY = "DELETE FROM login_failure WHERE throttle_key = ?";

    /**
     * How many failures between fleet-wide sweeps. Small enough that a spray of random names cannot carry
     * this many rows per window past the sweep, large enough that a sweep is not part of every failure's
     * price. The throttle witness pins the cadence from the table's own contents, so re-tuning this number
     * is a deliberate act, not a silent one.
     */
    static final int SWEEP_EVERY = 64;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final AtomicInteger failuresUntilSweep = new AtomicInteger(SWEEP_EVERY);

    public JdbcLoginThrottle(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Override
    public void recordFailure(String key, Instant at) {
        transactions.executeWithoutResult(status -> {
            long windowStart = windowStart(at).toEpochMilli();
            if (failuresUntilSweep.decrementAndGet() <= 0) {
                failuresUntilSweep.set(SWEEP_EVERY);
                jdbc.update(DELETE_EXPIRED_ANYWHERE, windowStart);
            }
            jdbc.update(DELETE_EXPIRED, key, windowStart);
            jdbc.update(INSERT_FAILURE, key, at.toEpochMilli());
        });
    }

    @Override
    public boolean isBlocked(String key, Instant at, int maxFailures, Duration window) {
        Integer counted = jdbc.queryForObject(
                COUNT_WINDOW, Integer.class, key, at.minus(window).toEpochMilli());
        return counted != null && counted >= maxFailures;
    }

    @Override
    public void clear(String key) {
        jdbc.update(DELETE_KEY, key);
    }

    /**
     * Rows are pruned against the longest window any caller asks about, not the source window: the account rule
     * looks back an hour, and pruning to fifteen minutes on every write would forget the half that matters.
     */
    private static Instant windowStart(Instant at) {
        return at.minus(LoginThrottle.ACCOUNT_WINDOW);
    }
}
