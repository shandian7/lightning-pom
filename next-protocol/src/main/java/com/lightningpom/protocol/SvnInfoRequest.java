package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Asks one runner for the revision an SVN URL currently answers (M13b-4).
 *
 * <p>It is the cron poll's whole request: no workspace, no command, no artifacts. The control plane
 * compares the answer with the revision the last successful run built and starts an SVN build only when the
 * repository moved, so a timer that fires every few minutes does not leave a build run - or a checkout - behind
 * on every tick.
 *
 * <p>The revision is the configuration's own ref: null/{@code HEAD} asks for the repository head, a decimal
 * revision asks what that pinned revision resolves to. The credential is the repository row's opened envelope,
 * exactly as {@link SvnBuildOpen#auth()} carries it, and {@code trustAnchor} is the row's PEM anchor the client
 * needs for an https server the system trusts only through that file.
 */
public record SvnInfoRequest(
        String requestId,
        String repositoryUrl,
        String revision,
        BuildAuth auth,
        String trustAnchor,
        long timeoutMillis) {

    public static final long MIN_TIMEOUT_MILLIS = 1_000;
    public static final long MAX_TIMEOUT_MILLIS = 10L * 60 * 1000;
    /** A poll is one round trip; ten seconds keeps a dead repository from stalling the whole cron scan. */
    public static final long DEFAULT_TIMEOUT_MILLIS = 10L * 1000;

    public static final int MAX_URL_CHARS = 512;
    public static final int MAX_TRUST_ANCHOR_CHARS = 8_192;

    public SvnInfoRequest {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        Objects.requireNonNull(repositoryUrl, "repositoryUrl");
        if (repositoryUrl.isBlank() || repositoryUrl.length() > MAX_URL_CHARS) {
            throw new IllegalArgumentException("repositoryUrl must be 1 to " + MAX_URL_CHARS + " characters");
        }
        WireText.requireNoControl(repositoryUrl, "repositoryUrl");
        int schemeEnd = repositoryUrl.indexOf("://");
        if (schemeEnd < 0) {
            throw new IllegalArgumentException("repositoryUrl uses http, https, svn or svn+ssh");
        }
        String scheme = repositoryUrl.substring(0, schemeEnd + 3);
        if (!scheme.equals("http://")
                && !scheme.equals("https://")
                && !scheme.equals("svn://")
                && !scheme.equals("svn+ssh://")) {
            throw new IllegalArgumentException("repositoryUrl uses http, https, svn or svn+ssh");
        }
        if (!scheme.equals("svn+ssh://")
                && repositoryUrl.substring(scheme.length()).contains("@")) {
            throw new IllegalArgumentException(
                    "repositoryUrl does not carry credentials - the repository row is where a secret lives");
        }
        if (scheme.equals("svn+ssh://")) {
            int at = repositoryUrl.indexOf('@');
            int slash = repositoryUrl.indexOf('/', scheme.length());
            if (at >= 0
                    && (slash < 0 || at < slash)
                    && repositoryUrl.substring(scheme.length(), at).contains(":")) {
                throw new IllegalArgumentException(
                        "repositoryUrl does not carry credentials - the repository row is where a secret lives");
            }
        }
        if (revision != null && !revision.isBlank() && !revision.matches("HEAD|[0-9]{1,18}")) {
            throw new IllegalArgumentException("revision is HEAD or a decimal SVN revision");
        }
        if (trustAnchor != null) {
            if (trustAnchor.length() > MAX_TRUST_ANCHOR_CHARS) {
                throw new IllegalArgumentException("trustAnchor is at most " + MAX_TRUST_ANCHOR_CHARS + " characters");
            }
            WireText.requireWellFormed(trustAnchor, "trustAnchor");
        }
        if (timeoutMillis < MIN_TIMEOUT_MILLIS || timeoutMillis > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("timeoutMillis must be between " + MIN_TIMEOUT_MILLIS + " and "
                    + MAX_TIMEOUT_MILLIS + ", got " + timeoutMillis);
        }
    }

    /** The usual poll: the repository head, the row's credential and its trust anchor. */
    public SvnInfoRequest(String requestId, String repositoryUrl, BuildAuth auth, String trustAnchor) {
        this(requestId, repositoryUrl, null, auth, trustAnchor, DEFAULT_TIMEOUT_MILLIS);
    }

    @Override
    public String toString() {
        return "SvnInfoRequest[requestId=" + requestId + ", url=" + repositoryUrl + ", revision="
                + (revision == null ? "HEAD" : revision) + ", auth=" + auth + ", trustAnchor="
                + (trustAnchor == null ? "none" : "configured") + "]";
    }
}
