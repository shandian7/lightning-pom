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
package com.lightningpom.protocol;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The one bound an image reference passes before it becomes an engine argument or a column in the chain.
 *
 * <p>Docker's own grammar is wider than this on purpose: a reference may carry a registry host with a port,
 * a repository path, a tag and a digest. What is refused here is everything that would make the string mean
 * something to a shell or a URL rather than to the engine - whitespace, a leading dash, control characters -
 * and everything longer than the wire's own ceiling.
 *
 * <p>{@link #registryHost} answers the other half of that grammar: which registry a reference names. It is the
 * value a credential must be paired with, and the reason a pull can no longer be told "use this secret" while
 * the image names somebody else's host.
 */
public final class DockerImageRef {

    public static final int MAX_CHARS = 512;

    /** The registry Docker uses when the first path component is not host-shaped. */
    public static final String DOCKER_HUB = "docker.io";

    private static final Pattern REFERENCE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.:/@-]*");

    private DockerImageRef() {}

    public static String require(String image) {
        if (image == null || image.isEmpty()) {
            throw new IllegalArgumentException("an image reference is required");
        }
        if (image.length() > MAX_CHARS) {
            throw new IllegalArgumentException("an image reference is at most " + MAX_CHARS + " characters");
        }
        if (!REFERENCE.matcher(image).matches()) {
            throw new IllegalArgumentException("an image reference carries only registry, repository, tag and"
                    + " digest characters, and does not start with a dash");
        }
        return image;
    }

    /**
     * The registry an image reference names, in Docker's own reading: the first segment before a {@code /} is a
     * registry only when it contains a dot or a colon, or is {@code localhost}; otherwise the reference belongs to
     * Docker Hub. Lower-cased, and {@code index.docker.io} is the same registry as {@code docker.io}.
     *
     * @throws IllegalArgumentException when the reference is not one {@link #require} admits
     */
    public static String registryHost(String image) {
        require(image);
        int slash = image.indexOf('/');
        if (slash < 0) {
            return DOCKER_HUB;
        }
        String first = image.substring(0, slash);
        boolean registryShaped =
                first.indexOf('.') >= 0 || first.indexOf(':') >= 0 || "localhost".equalsIgnoreCase(first);
        if (!registryShaped) {
            return DOCKER_HUB;
        }
        String normalized = first.toLowerCase(Locale.ROOT);
        return "index.docker.io".equals(normalized) ? DOCKER_HUB : normalized;
    }
}
