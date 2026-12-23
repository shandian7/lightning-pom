package com.lightningpom.core.build;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * The shape an SVN repository URL may take before it becomes a key and the address a build checks out.
 *
 * <p>The schemes are the ones the system {@code svn} client can reach without a local file: http(s), svn and
 * svn+ssh. A URL never carries a password; the row's envelope is the only credential store. An ssh login name
 * rides in the URL for the same transport reason git's scp form does, but a colon in the user-info is refused
 * because that is a password spelling.
 */
public final class SvnUrls {

    public static final int MAX_CHARS = 512;

    private SvnUrls() {}

    public static String require(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("an svn repository url is required");
        }
        String trimmed = url.trim();
        if (trimmed.length() > MAX_CHARS) {
            throw new IllegalArgumentException("an svn repository url is at most " + MAX_CHARS + " characters");
        }
        if (trimmed.chars().anyMatch(Character::isWhitespace) || trimmed.contains("\\")) {
            throw new IllegalArgumentException("an svn repository url cannot contain whitespace or backslashes");
        }
        URI parsed;
        try {
            parsed = new URI(trimmed);
        } catch (URISyntaxException malformed) {
            throw new IllegalArgumentException("an svn repository url is not a valid URL", malformed);
        }
        String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https") && !scheme.equals("svn") && !scheme.equals("svn+ssh")) {
            throw new IllegalArgumentException("an svn repository url uses http, https, svn or svn+ssh");
        }
        if (parsed.getHost() == null || parsed.getHost().isBlank()) {
            throw new IllegalArgumentException("an svn repository url names a host");
        }
        if (parsed.getRawUserInfo() != null) {
            if (!scheme.equals("svn+ssh") || parsed.getRawUserInfo().contains(":")) {
                throw new IllegalArgumentException(
                        "an svn repository url does not carry credentials - record them on the repository row instead");
            }
        }
        if (parsed.getRawQuery() != null || parsed.getRawFragment() != null) {
            throw new IllegalArgumentException("an svn repository url cannot carry a query or fragment");
        }
        String user = parsed.getRawUserInfo() == null ? "" : parsed.getRawUserInfo() + "@";
        String path = parsed.getRawPath() == null ? "" : parsed.getRawPath();
        return scheme + "://" + user + parsed.getHost().toLowerCase(Locale.ROOT)
                + (parsed.getPort() < 0 ? "" : ":" + parsed.getPort()) + path;
    }
}
