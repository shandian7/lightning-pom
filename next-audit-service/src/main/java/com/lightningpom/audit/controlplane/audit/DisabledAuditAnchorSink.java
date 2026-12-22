package com.lightningpom.audit.controlplane.audit;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditAnchor;
import com.lightningpom.core.audit.AuditAnchorSink;
import java.util.Optional;

/**
 * The sink for a deployment that has not put its anchors anywhere yet.
 *
 * <p>Anchoring is off unless {@code lightningpom.audit.anchor-directory} names a directory, and that default is
 * deliberate: writing witnesses beside a database nobody asked to watch is the kind of silent state change that
 * surprises an operator during an upgrade. What it must not do is pretend. {@link #enabled()} answers no, the
 * scheduler says so once per start, and {@code AuditAnchorKeeper.verify} reports "no anchor has been published"
 * rather than an intact chain it never compared.
 */
public final class DisabledAuditAnchorSink implements AuditAnchorSink {

    @Override
    public boolean enabled() {
        return false;
    }

    @Override
    public void publish(AuditAnchor anchor) {
        throw new IllegalStateException("no audit anchor directory is configured; set"
                + " lightningpom.audit.anchor-directory (LIGHTNINGPOM_AUDIT_ANCHOR_DIRECTORY) to enable anchoring");
    }

    @Override
    public Optional<AuditAnchor> latest(TenantId tenant) {
        return Optional.empty();
    }
}
