package com.lightningpom.asset.client;

/**
 * The body of one package fetch: the address the release channel published.
 *
 * <p>Only the address travels. The file itself comes back as the response body, because the target path is
 * the caller's own ground and the owner service cannot write to it.
 */
public record ReleasePackageRequest(String url) {}
