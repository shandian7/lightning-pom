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

import java.util.List;
import java.util.function.Function;

/**
 * A page and the exact total behind it.
 *
 * <p>{@code records} is what the query returned; {@code total} is a second {@code COUNT(*)} over the
 * same predicate, not an estimate and not {@code records.size()}. Keeping the two apart is what lets a
 * console show "1-20 of 137" and jump to a page without guessing. {@code pages} is carried rather than
 * derived on the client so that the empty case has one definition: zero rows means zero pages, not one
 * empty page.
 *
 * <p>The constructor refuses a {@code pages} value that disagrees with {@code total} and {@code size}.
 * A page that reports its own arithmetic incorrectly is worse than a missing page count: every caller
 * would trust it.
 */
public record PageResult<T>(List<T> records, int total, int size, int current, int pages) {

    public PageResult {
        records = List.copyOf(records);
        if (total < 0) {
            throw new IllegalArgumentException("total must not be negative; got: " + total);
        }
        if (current < 1) {
            throw new IllegalArgumentException("current must be at least 1; got: " + current);
        }
        if (size < 1) {
            throw new IllegalArgumentException("size must be at least 1; got: " + size);
        }
        int expected = total == 0 ? 0 : (total + size - 1) / size;
        if (pages != expected) {
            throw new IllegalArgumentException(
                    "pages must be " + expected + " for total " + total + " and size " + size + "; got: " + pages);
        }
    }

    public static <T> PageResult<T> of(List<T> records, int total, PageRequest request) {
        return new PageResult<>(records, total, request.size(), request.current(), request.pages(total));
    }

    public static <T> PageResult<T> empty(PageRequest request) {
        return of(List.of(), 0, request);
    }

    /** The same page with every record translated; the count and the page numbers do not move. */
    public <R> PageResult<R> map(Function<? super T, ? extends R> mapper) {
        List<R> mapped = records.stream().<R>map(mapper).toList();
        return new PageResult<>(mapped, total, size, current, pages);
    }
}
