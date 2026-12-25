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
package com.lightningpom.pipeline.core.pipeline;

import java.util.ArrayDeque;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Validates the bounded regular-expression subset accepted by the {@code matches} expression function. */
final class PipelineRegexValidator {

    private static final int MAX_LENGTH = 256;
    private static final int MAX_REPETITION = 1000;

    private PipelineRegexValidator() {}

    static void validateRegex(String regex) {
        if (regex == null || regex.length() > MAX_LENGTH || regex.contains("(?")) {
            throw new PipelineConditionInvalidException("matches pattern is outside the safe subset");
        }
        compile(regex);
        new Scan(regex).run();
    }

    private static void compile(String regex) {
        try {
            Pattern.compile(regex);
        } catch (PatternSyntaxException invalid) {
            throw new PipelineConditionInvalidException("matches pattern is invalid: " + invalid.getDescription());
        }
    }

    private static boolean hasRegexRisk(String value) {
        boolean inClass = false;
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (current == '\\') {
                index++;
            } else if (current == '[') {
                inClass = true;
            } else if (current == ']') {
                inClass = false;
            } else if (!inClass && "*+?|{".indexOf(current) >= 0) {
                return true;
            }
        }
        return false;
    }

    private record Repetition(int minimum, int maximum, boolean openEnded) {}

    private static final class Scan {
        private final String regex;
        private final ArrayDeque<Integer> groups = new ArrayDeque<>();
        private int variable;
        private boolean inClass;

        private Scan(String regex) {
            this.regex = regex;
        }

        private void run() {
            for (int index = 0; index < regex.length(); index++) {
                char current = regex.charAt(index);
                if (current == '\\') {
                    index = skipEscape(index);
                } else if (!inClass && current == '[') {
                    inClass = true;
                } else if (inClass) {
                    inClass = current != ']';
                } else {
                    index = consume(current, index);
                }
            }
            if (!groups.isEmpty() || variable > 1) {
                throw new PipelineConditionInvalidException("matches pattern is outside the safe subset");
            }
        }

        private int skipEscape(int index) {
            if (index + 1 >= regex.length()) {
                throw new PipelineConditionInvalidException("matches pattern is malformed");
            }
            char escaped = regex.charAt(index + 1);
            if (escaped >= '1' && escaped <= '9') {
                throw new PipelineConditionInvalidException("matches backreferences are not allowed");
            }
            return index + 1;
        }

        private int consume(char current, int index) {
            if (current == '(') {
                groups.push(index);
            } else if (current == ')' && !groups.isEmpty()) {
                checkGroupQuantifier(index);
            } else if ("*+?".indexOf(current) >= 0) {
                variable++;
            } else if (current == '{') {
                return consumeRepetition(index);
            }
            return index;
        }

        private void checkGroupQuantifier(int close) {
            int open = groups.pop();
            int next = close + 1;
            boolean repeated = next < regex.length() && "*+?{".indexOf(regex.charAt(next)) >= 0;
            if (repeated && hasRegexRisk(regex.substring(open + 1, close))) {
                throw new PipelineConditionInvalidException("matches nested or ambiguous repetition is not allowed");
            }
        }

        private int consumeRepetition(int start) {
            int end = regex.indexOf('}', start + 1);
            if (end < 0) {
                throw new PipelineConditionInvalidException("matches pattern is malformed");
            }
            Repetition repetition = parseRepetition(regex.substring(start + 1, end));
            if (repetition.openEnded() || repetition.maximum() > repetition.minimum()) {
                variable++;
            }
            return end;
        }

        private static Repetition parseRepetition(String repeat) {
            int comma = repeat.indexOf(',');
            try {
                int minimum = Integer.parseInt(comma < 0 ? repeat : repeat.substring(0, comma));
                boolean openEnded = comma >= 0 && repeat.substring(comma + 1).isEmpty();
                int maximum = openEnded
                        ? Integer.MAX_VALUE
                        : comma < 0 ? minimum : Integer.parseInt(repeat.substring(comma + 1));
                if (minimum < 0 || maximum < minimum || (!openEnded && maximum > MAX_REPETITION)) {
                    throw new PipelineConditionInvalidException("matches repetition is outside the safe subset");
                }
                return new Repetition(minimum, maximum, openEnded);
            } catch (NumberFormatException _) {
                throw new PipelineConditionInvalidException("matches repetition is invalid");
            }
        }
    }
}
