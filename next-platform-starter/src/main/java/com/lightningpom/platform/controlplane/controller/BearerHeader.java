/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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
