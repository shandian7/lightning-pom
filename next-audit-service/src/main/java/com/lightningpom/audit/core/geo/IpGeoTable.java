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
package com.lightningpom.audit.core.geo;

import com.lightningpom.core.geo.IpAddresses;
import com.lightningpom.core.geo.IpScope;
import java.util.List;

/**
 * An immutable, sorted table of IPv4 ranges and their place labels, searched by binary search.
 *
 * <p>Ranges are validated non-overlapping and ordered at construction, so a lookup is one branch of a binary
 * search and never depends on how the dataset file happened to be sorted. A lookup never throws: a value
 * that is not an address, an IPv6 public address (the table holds IPv4 ranges) or an address outside every
 * range all come back as an answer with a null location, which the console renders as "未知" rather than as
 * a failed page.
 */
public final class IpGeoTable {

    private static final IpGeoTable EMPTY = new IpGeoTable(new long[0], new long[0], new String[0]);

    private final long[] starts;
    private final long[] ends;
    private final String[] labels;

    private IpGeoTable(long[] starts, long[] ends, String[] labels) {
        this.starts = starts;
        this.ends = ends;
        this.labels = labels;
    }

    public static IpGeoTable empty() {
        return EMPTY;
    }

    /**
     * Builds a table from ranges already sorted by start address. Adjacent ranges are permitted (a dataset
     * commonly lists one prefix per city); overlapping ranges are not, because which label wins would then
     * depend on order.
     *
     * @throws IllegalArgumentException when two ranges overlap or a range is inverted
     */
    public static IpGeoTable of(List<Range> sorted) {
        long[] s = new long[sorted.size()];
        long[] e = new long[sorted.size()];
        String[] l = new String[sorted.size()];
        long previousEnd = -1;
        for (int i = 0; i < sorted.size(); i++) {
            Range range = sorted.get(i);
            if (range.start() < 0 || range.end() < range.start() || range.end() > 0xffffffffL) {
                throw new IllegalArgumentException("ip range is inverted or outside IPv4: line " + (i + 1));
            }
            if (range.start() <= previousEnd) {
                throw new IllegalArgumentException("ip ranges overlap or are unsorted at line " + (i + 1));
            }
            s[i] = range.start();
            e[i] = range.end();
            l[i] = range.label();
            previousEnd = range.end();
        }
        return new IpGeoTable(s, e, l);
    }

    public int size() {
        return starts.length;
    }

    /** Resolves one recorded address; never throws. */
    public IpGeoView resolve(String rawIp) {
        byte[] addr = IpAddresses.parse(rawIp);
        if (addr == null) {
            return IpGeoView.none();
        }
        IpScope scope = IpAddresses.scopeOf(addr);
        if (scope != IpScope.PUBLIC) {
            return new IpGeoView(scope, null);
        }
        if (addr.length != 4) {
            return new IpGeoView(IpScope.PUBLIC, null);
        }
        return new IpGeoView(IpScope.PUBLIC, locate(IpAddresses.toLong(addr, 0)));
    }

    /** The label covering {@code ipv4}, or null when no range covers it. */
    public String locate(long ipv4) {
        int low = 0;
        int high = starts.length - 1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            if (ipv4 < starts[mid]) {
                high = mid - 1;
            } else if (ipv4 > ends[mid]) {
                low = mid + 1;
            } else {
                return labels[mid];
            }
        }
        return null;
    }

    /** One inclusive IPv4 range and the place label it resolves to. */
    public record Range(long start, long end, String label) {}
}
