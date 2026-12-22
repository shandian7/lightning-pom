package com.lightningpom.core.observation;

/**
 * The one place a lost audit event is recorded and written down.
 *
 * <p>Twenty-odd use cases book an act through a unit of work after a side effect has already happened on a
 * customer machine. When that bookkeeping transaction rolls back, the side effect stands and the sequence
 * number and the chain head roll away together, so every integrity query still reports zero gaps. The counter
 * and this log line are the only honest evidence such a loss leaves, and both of them used to be written by
 * hand, twenty-odd times, with a format only a reader of that one file could check.
 *
 * <p>One helper owns the shape now: the count, the {@code AUDIT_GAP} prefix, the cause, and the
 * {@code chainCheckCannotDetect=true} suffix that says out loud that the chain check cannot see this. A caller
 * supplies only what is specific to it, and a change to the format lands in one place.
 */
public final class AuditGapSupport {

    private AuditGapSupport() {}

    /**
     * Records one lost audit event and writes the line that is its evidence.
     *
     * @param gaps the counter the operations page reads
     * @param log the logger the line goes to
     * @param subject what was booked and not recorded, for example {@code action=command.dispatch runId=... tenant=...}
     * @param cause the failure that rolled the booking back
     */
    public static void record(AuditGapCounter gaps, System.Logger log, String subject, RuntimeException cause) {
        gaps.record();
        log.log(
                System.Logger.Level.ERROR,
                "AUDIT_GAP " + subject + " cause=" + cause.getClass().getSimpleName() + " chainCheckCannotDetect=true");
    }
}
