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
package com.lightningpom.core.page;

/**
 * One page of a database-backed list.
 *
 * <p>The console asks for a page by number, not by offset: an operator who has just deleted a row
 * should not skip a row because the offset they were holding moved. {@code current} is therefore
 * one-based and {@code size} is the page length; the adapter turns the pair into {@code LIMIT ? OFFSET ?}.
 *
 * <p>The upper bound is a request bound, not a data bound. A caller that asks for more than
 * {@link #MAX_SIZE} is refused rather than silently capped, because a capped answer to "give me 5000"
 * is the same lie as an unbounded one: the reader cannot tell what they did not receive. The previous
 * response-edge window had the same problem and answered it with a {@code truncated} flag; pagination
 * replaces that flag with an exact page count.
 */
public record PageRequest(int current, int size) {

    public static final int DEFAULT_SIZE = 10;
    public static final int MAX_SIZE = 200;

    public PageRequest {
        if (current < 1) {
            throw new IllegalArgumentException("current must be at least 1; got: " + current);
        }
        if (size < 1 || size > MAX_SIZE) {
            throw new IllegalArgumentException("size must be between 1 and " + MAX_SIZE + "; got: " + size);
        }
    }

    /** The request a controller reads from absent or partial query parameters. */
    public static PageRequest of(Integer current, Integer size) {
        return new PageRequest(current == null ? 1 : current, size == null ? DEFAULT_SIZE : size);
    }

    public long offset() {
        return (long) (current - 1) * size;
    }

    /** Total pages for a known row count; an empty result has zero pages, as MyBatis-Plus reports it. */
    public int pages(int total) {
        return total == 0 ? 0 : (total + size - 1) / size;
    }
}
