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

/** Minimal JSONPath walker for {@code $.field[0]['key']} expressions; behaviour unchanged. */
final class PipelineJsonPath {

    private record Step(int nextIndex, Object value) {}

    private PipelineJsonPath() {}

    static Object apply(Object value, String path) {
        if ("$".equals(path)) {
            return value;
        }
        Object current = value;
        for (int index = 1; index < path.length(); ) {
            Step step = nextStep(current, path, index);
            current = step.value();
            index = step.nextIndex();
        }
        return current;
    }

    private static Step nextStep(Object current, String path, int index) {
        char marker = path.charAt(index);
        if (marker == '.') {
            return fieldStep(current, path, index);
        }
        if (marker == '[') {
            return bracketStep(current, path, index);
        }
        throw new PipelineConditionInvalidException("jsonPath is malformed");
    }

    private static Step fieldStep(Object current, String path, int dotIndex) {
        int start = dotIndex + 1;
        int end = start;
        while (end < path.length() && path.charAt(end) != '.' && path.charAt(end) != '[') {
            end++;
        }
        return new Step(end, PipelineScalarValues.child(current, path.substring(start, end)));
    }

    private static Step bracketStep(Object current, String path, int openIndex) {
        int end = path.indexOf(']', openIndex);
        if (end < 0) {
            throw new PipelineConditionInvalidException("jsonPath is malformed");
        }
        return new Step(
                end + 1,
                bracketValue(current, path.substring(openIndex + 1, end).trim()));
    }

    private static Object bracketValue(Object current, String key) {
        if (quoted(key)) {
            return PipelineScalarValues.child(current, key.substring(1, key.length() - 1));
        }
        return current instanceof java.util.List<?> list ? list.get(Integer.parseInt(key)) : null;
    }

    private static boolean quoted(String key) {
        return (key.startsWith("'") && key.endsWith("'")) || (key.startsWith("\"") && key.endsWith("\""));
    }
}
