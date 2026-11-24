package com.lightningpom.protocol;

import java.util.Objects;

/**
 * What one SVN revision poll answers: the revision the URL currently resolves to, or the platform reason
 * code that stopped the poll (M13b-4).
 *
 * <p>Exactly one of the two fields is set. A reason code is the same vocabulary a build end uses
 * ({@code SVN_AUTH_FAILED}, {@code SVN_FORBIDDEN}, {@code SVN_UNAVAILABLE}, {@code SVN_FAILED}), so a timer
 * that cannot reach the repository says why in the one place an operator already reads build failures. The
 * detail stays on the runner: this frame carries no transcript and no secret.
 */
public record SvnInfoResult(String requestId, String revision, String failed) {

    public SvnInfoResult {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        if ((revision == null) == (failed == null)) {
            throw new IllegalArgumentException("an svn info answer carries a revision or a failure, not both");
        }
        if (revision != null && !revision.matches("[0-9]{1,18}")) {
            throw new IllegalArgumentException("revision is a decimal SVN revision");
        }
        if (failed != null && !failed.matches("[A-Z][A-Z0-9_]{0,63}")) {
            throw new IllegalArgumentException("failed is a platform reason code");
        }
    }

    public static SvnInfoResult answered(String requestId, String revision) {
        return new SvnInfoResult(requestId, revision, null);
    }

    public static SvnInfoResult failed(String requestId, String reason) {
        return new SvnInfoResult(requestId, null, reason);
    }

    public boolean succeeded() {
        return failed == null;
    }
}
