package com.lightningpom.core.system;

import java.time.Instant;

/**
 * One release the platform can install, in the shape the installer needs.
 *
 * <p>The channel answers "what is the newest release of this component" and "what is this exact version".
 * It deliberately does not download: the download is a separate step because the platform must verify the
 * signature before it unpacks, and a channel that hid the bytes would hide the only thing the trust model
 * is built on.
 *
 * @param signature the package's detached Ed25519 signature, base64, when the channel can read it inline
 *     (the local directory does); blank when it is only downloadable - every channel keeps it beside the
 *     package as {@code <packageName>.sig}, so the installer derives that name rather than being handed a
 *     second address
 * @param downloadUrl where the package bytes come from - an absolute URL for a remote channel, a
 *     {@code file:} URI for a local directory
 */
public record ReleaseInfo(
        String component,
        String version,
        String packageName,
        String sha256,
        long sizeBytes,
        String signature,
        String downloadUrl,
        String notes,
        Instant publishedAt) {}
