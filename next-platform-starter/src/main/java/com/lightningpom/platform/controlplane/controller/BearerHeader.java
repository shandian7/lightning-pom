package com.lightningpom.platform.controlplane.controller;

/**
 * The one Authorization header spelling the public trigger doors accept. A missing header, another scheme and an
 * empty value all arrive at the use case as "no token", which is the same 401 an unknown token gets - the caller
 * learns nothing about which part of its request was wrong.
 */
public final class BearerHeader {

    private static final String PREFIX = "Bearer ";

    private BearerHeader() {}

    public static String token(String authorization) {
        if (authorization == null || authorization.length() <= PREFIX.length()) {
            return null;
        }
        if (!authorization.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            return null;
        }
        String token = authorization.substring(PREFIX.length()).trim();
        return token.isEmpty() ? null : token;
    }
}
