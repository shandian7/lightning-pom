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
package com.lightningpom.arch;

import java.util.List;

/**
 * The ADR 0012 license block, and the one operation the size ratchets need from it: strip the
 * boilerplate before counting lines, so a file that shrank cannot hide behind the header that was
 * added to it, and a file that grew by one line of code still reds.
 *
 * <p>The match is keyed on the copyright line rather than on "the first comment", so a class
 * javadoc is never mistaken for the license header. The block terminator is accepted with and
 * without its leading space, because the Spotless template and a hand-written block comment spell
 * it differently.
 */
final class LicenseHeaders {

    private static final String COPYRIGHT = "Copyright 2026 LightningPom contributors";

    private LicenseHeaders() {}

    static List<String> withoutHeader(List<String> lines) {
        if (lines.isEmpty() || !lines.getFirst().equals("/*")) {
            return lines;
        }
        int end = -1;
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.equals("*/") || line.equals(" */")) {
                end = i;
                break;
            }
        }
        boolean license = end >= 0 && lines.subList(0, end + 1).stream().anyMatch(line -> line.contains(COPYRIGHT));
        if (!license) {
            return lines;
        }
        int first = end + 1;
        if (first < lines.size() && lines.get(first).isBlank()) {
            first++;
        }
        return lines.subList(first, lines.size());
    }
}
