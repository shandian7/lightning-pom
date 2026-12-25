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
package com.lightningpom.core.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.ResourceBundle;
import org.junit.jupiter.api.Test;

/**
 * The one line a lost audit event leaves behind.
 *
 * <p>Twenty-odd use cases used to write this by hand; the format is now one helper. What a reader depends on is
 * the vocabulary: the {@code AUDIT_GAP} prefix, the cause, and the {@code chainCheckCannotDetect=true} suffix
 * that says out loud that no integrity query over the chain can see this loss.
 */
class AuditGapSupportTest {

    private static final class RecordingLogger implements System.Logger {
        private final List<String> lines = new ArrayList<>();

        @Override
        public String getName() {
            return "audit-gap-test";
        }

        @Override
        public boolean isLoggable(Level level) {
            return true;
        }

        @Override
        public void log(Level level, ResourceBundle bundle, String message, Throwable thrown) {
            lines.add(thrown == null ? message : message + " / " + thrown);
        }

        @Override
        public void log(Level level, ResourceBundle bundle, String format, Object... params) {
            lines.add(params == null || params.length == 0 ? format : String.format(format, params));
        }
    }

    @Test
    void countsTheLossAndWritesOneLineInOneFormat() {
        AuditGapCounter gaps = new AuditGapCounter();
        RecordingLogger log = new RecordingLogger();

        AuditGapSupport.record(gaps, log, "action=command.dispatch runId=r1", new IllegalStateException("rolled back"));

        assertEquals(1, gaps.count());
        assertEquals(1, log.lines.size());
        String line = log.lines.getFirst();
        assertTrue(line.startsWith("AUDIT_GAP "), line);
        assertTrue(line.contains("action=command.dispatch runId=r1"), line);
        assertTrue(line.contains("cause=IllegalStateException"), line);
        assertTrue(line.endsWith("chainCheckCannotDetect=true"), line);
    }
}
