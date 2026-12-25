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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The page arithmetic put on the wire: one-based pages, exact totals, zero pages when empty. */
class PageTest {

    @Test
    void oneBasedPagesTurnIntoOffsets() {
        assertEquals(0, new PageRequest(1, 20).offset());
        assertEquals(20, new PageRequest(2, 20).offset());
        assertEquals(40, new PageRequest(3, 20).offset());
    }

    @Test
    void thePageCountRoundsUpAndAnEmptyResultHasNone() {
        assertEquals(0, new PageRequest(1, 20).pages(0));
        assertEquals(1, new PageRequest(1, 20).pages(1));
        assertEquals(1, new PageRequest(1, 20).pages(20));
        assertEquals(2, new PageRequest(1, 20).pages(21));
        assertEquals(7, new PageRequest(1, 20).pages(137));
    }

    @Test
    void aPageCarriesTheTotalItWasCountedFrom() {
        PageResult<String> page = PageResult.of(List.of("a", "b"), 137, new PageRequest(2, 20));
        assertEquals(List.of("a", "b"), page.records());
        assertEquals(137, page.total());
        assertEquals(20, page.size());
        assertEquals(2, page.current());
        assertEquals(7, page.pages());
    }

    @Test
    void aPageThatMiscountsItselfIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new PageResult<>(List.of("a"), 137, 20, 1, 6));
        assertThrows(IllegalArgumentException.class, () -> new PageResult<>(List.of(), 0, 20, 1, 1));
    }

    @Test
    void requestsOutsideTheBoundsAreMalformed() {
        assertThrows(IllegalArgumentException.class, () -> new PageRequest(0, 20));
        assertThrows(IllegalArgumentException.class, () -> new PageRequest(1, 0));
        assertThrows(IllegalArgumentException.class, () -> new PageRequest(1, PageRequest.MAX_SIZE + 1));
    }

    @Test
    void absentQueryParametersFallBackToTheFirstPage() {
        PageRequest defaults = PageRequest.of(null, null);
        assertEquals(1, defaults.current());
        assertEquals(PageRequest.DEFAULT_SIZE, defaults.size());
        assertEquals(50, PageRequest.of(3, 25).offset());
    }

    @Test
    void mappingKeepsTheCountAndThePageNumbers() {
        PageResult<Integer> page =
                PageResult.of(List.of("a", "bb"), 7, new PageRequest(2, 2)).map(String::length);
        assertEquals(List.of(1, 2), page.records());
        assertEquals(7, page.total());
        assertEquals(2, page.current());
        assertEquals(4, page.pages());
    }
}
