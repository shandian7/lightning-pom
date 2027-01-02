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
package com.lightningpom.core.geo;

/**
 * Literal-only IPv4/IPv6 parsing and scope classification.
 *
 * <p>Parsing is done by hand instead of through {@link java.net.InetAddress#getByName}: that call falls back
 * to a DNS lookup for anything it does not recognise as a literal, and a recorded audit value is
 * attacker-influenced text that must never turn a log page into an outbound query. Only dotted-quad IPv4 and
 * colon-form IPv6 literals are accepted; anything else is "not an address".
 */
public final class IpAddresses {

    private IpAddresses() {}

    /** A parsed address: four octets for IPv4, sixteen for IPv6, or null when the text is not a literal. */
    public static byte[] parse(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 45) {
            return null;
        }
        return trimmed.indexOf(':') >= 0 ? parseV6(trimmed) : parseV4(trimmed);
    }

    public static long toLong(byte[] addr, int offset) {
        long value = 0;
        for (int i = 0; i < 4; i++) {
            value = (value << 8) | (addr[offset + i] & 0xffL);
        }
        return value;
    }

    public static IpScope scopeOf(byte[] addr) {
        if (addr == null) {
            return IpScope.NONE;
        }
        if (addr.length == 4) {
            return scopeOfV4(addr);
        }
        if (isV4Mapped(addr)) {
            return scopeOfV4(new byte[] {addr[12], addr[13], addr[14], addr[15]});
        }
        if (isLoopbackV6(addr)) {
            return IpScope.LOCAL;
        }
        int first = addr[0] & 0xff;
        int second = addr[1] & 0xff;
        if ((first & 0xfe) == 0xfc || (first == 0xfe && (second & 0xc0) == 0x80)) {
            return IpScope.PRIVATE;
        }
        return IpScope.PUBLIC;
    }

    private static IpScope scopeOfV4(byte[] addr) {
        int a = addr[0] & 0xff;
        int b = addr[1] & 0xff;
        if (a == 127) {
            return IpScope.LOCAL;
        }
        if (a == 10
                || (a == 172 && b >= 16 && b <= 31)
                || (a == 192 && b == 168)
                || (a == 169 && b == 254)
                || (a == 100 && b >= 64 && b <= 127)) {
            return IpScope.PRIVATE;
        }
        return IpScope.PUBLIC;
    }

    private static boolean isLoopbackV6(byte[] addr) {
        return allZero(addr, 15) && addr[15] == 1;
    }

    private static boolean isV4Mapped(byte[] addr) {
        return allZero(addr, 10) && (addr[10] & 0xff) == 0xff && (addr[11] & 0xff) == 0xff;
    }

    private static boolean allZero(byte[] addr, int upto) {
        for (int i = 0; i < upto; i++) {
            if (addr[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static byte[] parseV4(String text) {
        String[] parts = text.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            int value = parseOctet(parts[i]);
            if (value < 0) {
                return null;
            }
            out[i] = (byte) value;
        }
        return out;
    }

    private static int parseOctet(String part) {
        if (part.isEmpty() || part.length() > 3) {
            return -1;
        }
        if (part.length() > 1 && part.charAt(0) == '0') {
            return -1;
        }
        int value = 0;
        for (int i = 0; i < part.length(); i++) {
            char c = part.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            value = value * 10 + (c - '0');
        }
        return value <= 255 ? value : -1;
    }

    private static byte[] parseV6(String text) {
        V6Input input = v6Input(text);
        if (input == null) {
            return null;
        }
        String body = input.body();
        int doubleColon = body.indexOf("::");
        if (doubleColon >= 0 && body.indexOf("::", doubleColon + 1) >= 0) {
            return null;
        }
        int[] head = groups(body, 0, doubleColon >= 0 ? doubleColon : body.length());
        int[] tail = doubleColon >= 0 ? groups(body, doubleColon + 2, body.length()) : new int[0];
        if (head == null || tail == null) {
            return null;
        }
        int used = head.length + tail.length + (input.v4Tail() == null ? 0 : 2);
        if (doubleColon >= 0 ? used > 7 : used != 8) {
            return null;
        }
        return assemble(head, tail, input.v4Tail());
    }

    private static V6Input v6Input(String text) {
        int lastColon = text.lastIndexOf(':');
        if (lastColon < 0 || text.indexOf('.', lastColon) <= 0) {
            return new V6Input(text, null);
        }
        byte[] v4Tail = parseV4(text.substring(lastColon + 1));
        if (v4Tail == null) {
            return null;
        }
        String body =
                text.charAt(lastColon - 1) == ':' ? text.substring(0, lastColon + 1) : text.substring(0, lastColon);
        return new V6Input(body, v4Tail);
    }

    private record V6Input(String body, byte[] v4Tail) {}

    private static byte[] assemble(int[] head, int[] tail, byte[] v4Tail) {
        byte[] out = new byte[16];
        int pos = 0;
        for (int word : head) {
            out[pos++] = (byte) (word >> 8);
            out[pos++] = (byte) word;
        }
        pos += (8 - head.length - tail.length - (v4Tail == null ? 0 : 2)) * 2;
        for (int word : tail) {
            out[pos++] = (byte) (word >> 8);
            out[pos++] = (byte) word;
        }
        if (v4Tail != null) {
            System.arraycopy(v4Tail, 0, out, 12, 4);
        }
        return out;
    }

    private static int[] groups(String text, int from, int to) {
        if (from >= to) {
            return new int[0];
        }
        String part = text.substring(from, to);
        if (part.startsWith(":") || part.endsWith(":")) {
            return null;
        }
        String[] pieces = part.split(":", -1);
        int[] out = new int[pieces.length];
        for (int i = 0; i < pieces.length; i++) {
            String piece = pieces[i];
            if (piece.isEmpty() || piece.length() > 4) {
                return null;
            }
            int value = 0;
            for (int c = 0; c < piece.length(); c++) {
                int digit = Character.digit(piece.charAt(c), 16);
                if (digit < 0) {
                    return null;
                }
                value = (value << 4) | digit;
            }
            out[i] = value;
        }
        return out;
    }
}
