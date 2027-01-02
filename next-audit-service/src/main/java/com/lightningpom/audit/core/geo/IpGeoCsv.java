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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The text dataset format the platform accepts, both on upload and from the automatic update source.
 *
 * <p>One range per line, comma-separated, blank lines and {@code #} comments ignored:
 *
 * <pre>
 * start_ip,end_ip,country,province,city
 * 1.0.1.0,1.0.3.255,中国,福建省,福州市
 * 1.0.4.0/22,澳大利亚,维多利亚州,墨尔本
 * </pre>
 *
 * The first form is an inclusive range, the second a CIDR prefix (only the first column carries the prefix
 * and the remaining three columns are country/province/city). A header line
 * ({@code start_ip,end_ip,...} or {@code cidr,country,...}) is skipped. Every rejected line names its line
 * number so an operator can fix the file instead of guessing.
 */
public final class IpGeoCsv {

    /** The largest dataset text accepted, in characters; the shipped full IPv4 tables are one to two MB. */
    public static final int MAX_CHARS = 16 * 1024 * 1024;

    /** An upper bound on parsed rows so a pathological upload cannot exhaust the heap. */
    public static final int MAX_ROWS = 2_000_000;

    private IpGeoCsv() {}

    /** A parsed dataset: the usable table and how many accepted rows it came from. */
    public record Dataset(IpGeoTable table, int rows) {}

    /**
     * @throws IllegalArgumentException when the content is too large, has no rows, or has a malformed line
     */
    public static Dataset parse(String content) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("the dataset is empty");
        }
        if (content.length() > MAX_CHARS) {
            throw new IllegalArgumentException("the dataset is larger than " + MAX_CHARS + " characters");
        }
        List<Numbered> ranges = new ArrayList<>();
        collect(content, ranges);
        if (ranges.isEmpty()) {
            throw new IllegalArgumentException("the dataset has no data rows");
        }
        return new Dataset(validateAndSort(ranges), ranges.size());
    }

    private static void collect(String content, List<Numbered> out) {
        int lineNo = 0;
        boolean sawData = false;
        for (String rawLine : content.split("\\R", -1)) {
            lineNo++;
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (!sawData && isHeader(line)) {
                sawData = true;
                continue;
            }
            sawData = true;
            out.add(new Numbered(parseLine(line, lineNo), lineNo));
            if (out.size() > MAX_ROWS) {
                throw new IllegalArgumentException("the dataset has more than " + MAX_ROWS + " rows");
            }
        }
    }

    private static IpGeoTable validateAndSort(List<Numbered> ranges) {
        ranges.sort(Comparator.comparingLong((Numbered n) -> n.range().start()));
        List<IpGeoTable.Range> sorted = new ArrayList<>(ranges.size());
        long previousEnd = -1;
        for (Numbered numbered : ranges) {
            IpGeoTable.Range range = numbered.range();
            if (range.start() <= previousEnd) {
                throw new IllegalArgumentException("line " + numbered.lineNo()
                        + ": range overlaps the previous range at " + longToIp(range.start()));
            }
            sorted.add(range);
            previousEnd = range.end();
        }
        return IpGeoTable.of(sorted);
    }

    private record Numbered(IpGeoTable.Range range, int lineNo) {}

    private static boolean isHeader(String line) {
        String lower = line.toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("start_ip,") || lower.startsWith("start,") || lower.startsWith("cidr,");
    }

    private static IpGeoTable.Range parseLine(String line, int lineNo) {
        String[] cols = line.split(",", -1);
        if (cols.length < 4) {
            throw new IllegalArgumentException("line " + lineNo
                    + ": expected start_ip,end_ip,country,province,city or cidr,country,province,city");
        }
        long start;
        long end;
        int placeFrom;
        if (cols[0].contains("/")) {
            long[] range = parseCidr(cols[0].strip(), lineNo);
            start = range[0];
            end = range[1];
            placeFrom = 1;
        } else {
            if (cols.length < 5) {
                throw new IllegalArgumentException(
                        "line " + lineNo + ": a range row needs start_ip,end_ip,country,province,city");
            }
            start = parseV4(cols[0].strip(), lineNo, "start_ip");
            end = parseV4(cols[1].strip(), lineNo, "end_ip");
            if (end < start) {
                throw new IllegalArgumentException("line " + lineNo + ": end_ip is before start_ip");
            }
            placeFrom = 2;
        }
        String label = label(cols, placeFrom);
        if (label == null) {
            throw new IllegalArgumentException("line " + lineNo + ": the place columns are all empty");
        }
        return new IpGeoTable.Range(start, end, label);
    }

    private static String label(String[] cols, int from) {
        StringBuilder out = new StringBuilder();
        for (int i = from; i < cols.length && i < from + 3; i++) {
            String part = cols[i].strip();
            if (!part.isEmpty()) {
                if (!out.isEmpty()) {
                    out.append(' ');
                }
                out.append(part);
            }
        }
        return out.isEmpty() ? null : out.toString();
    }

    private static long[] parseCidr(String cidr, int lineNo) {
        int slash = cidr.indexOf('/');
        String address = cidr.substring(0, slash);
        long base = parseV4(address, lineNo, "cidr address");
        int prefix;
        try {
            prefix = Integer.parseInt(cidr.substring(slash + 1));
        } catch (NumberFormatException _) {
            throw new IllegalArgumentException("line " + lineNo + ": cidr prefix is not a number: " + cidr);
        }
        if (prefix < 0 || prefix > 32) {
            throw new IllegalArgumentException("line " + lineNo + ": cidr prefix must be 0 to 32");
        }
        long mask = prefix == 0 ? 0 : (0xffffffffL << (32 - prefix)) & 0xffffffffL;
        long start = base & mask;
        long end = start | (~mask & 0xffffffffL);
        return new long[] {start, end};
    }

    private static long parseV4(String text, int lineNo, String field) {
        byte[] addr = IpAddresses.parse(text);
        if (addr == null || addr.length != 4) {
            throw new IllegalArgumentException("line " + lineNo + ": " + field + " is not an IPv4 address: " + text);
        }
        return IpAddresses.toLong(addr, 0);
    }

    private static String longToIp(long value) {
        return ((value >>> 24) & 0xff) + "." + ((value >>> 16) & 0xff) + "." + ((value >>> 8) & 0xff) + "."
                + (value & 0xff);
    }
}
