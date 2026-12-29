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
package com.lightningpom.runner;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The three SVN reasons the poll defines, read off the client's own error codes.
 *
 * <p>The svn command line answers almost every failure with exit code 1, so the exit code alone cannot tell a
 * refused credential from an unreachable host. Its messages carry the APR error code ({@code svn: E170001:
 * Authorization failed}), which is the client's own vocabulary and stable across versions. This maps those
 * codes to the platform's three reasons; anything else stays a generic failure and the transcript keeps the
 * original text for the operator.
 *
 * <p>Precedence is credential first, then permission, then reachability: a message that carries both a
 * connection wrapper ({@code E170013}) and an authorization failure is a credential problem, not a network one.
 */
final class SvnFailureClassifier {

    static final String AUTH_FAILED = "SVN_AUTH_FAILED";
    static final String FORBIDDEN = "SVN_FORBIDDEN";
    static final String UNAVAILABLE = "SVN_UNAVAILABLE";

    private static final Pattern CODE = Pattern.compile("E([0-9]{6})");
    private static final Set<String> AUTH_CODES = Set.of("170001", "215004");
    private static final Set<String> FORBIDDEN_CODES = Set.of("175013");
    private static final Set<String> UNAVAILABLE_CODES =
            Set.of("170013", "175002", "670002", "120171", "230001", "180001", "000104", "000110", "000111");

    private SvnFailureClassifier() {}

    /** The platform reason the client's output names, or null when nothing in it is one of the three. */
    static String classify(String output) {
        if (output == null || output.isEmpty()) {
            return null;
        }
        boolean auth = false;
        boolean forbidden = false;
        boolean unavailable = false;
        Matcher matcher = CODE.matcher(output);
        while (matcher.find()) {
            String aprCode = matcher.group(1);
            // Precedence is credential first, then permission, then reachability; a message carrying both a
            // connection wrapper (E170013) and an authorization failure is a credential problem.
            auth |= AUTH_CODES.contains(aprCode);
            forbidden |= FORBIDDEN_CODES.contains(aprCode);
            unavailable |= UNAVAILABLE_CODES.contains(aprCode);
        }
        if (auth) {
            return AUTH_FAILED;
        }
        if (forbidden) {
            return FORBIDDEN;
        }
        return unavailable ? UNAVAILABLE : null;
    }
}
