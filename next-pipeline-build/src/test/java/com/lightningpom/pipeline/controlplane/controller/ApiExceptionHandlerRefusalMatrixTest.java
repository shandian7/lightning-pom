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
package com.lightningpom.pipeline.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.platform.controlplane.controller.CommandExceptionHandler;
import com.lightningpom.platform.controlplane.error.ErrorView;
import com.lightningpom.protocol.ErrorCode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Every protocol refusal code, asked one at a time of the handler that turns it into an HTTP status.
 *
 * <p>The defect this guard protects against was found by hand: the agent already distinguishes "this path is refused"
 * from "I could not read the file", and the platform flattened both into 400 — it told the caller to fix a
 * request that was already right. That was fixed by naming {@code INTERNAL} in the mapping, and the fix was
 * proven by removing the name and watching the status come back 400.
 *
 * <p>Nothing then checked the <em>rest</em> of the enum, and there is no way for anything to notice the next
 * time a code is added: a member nobody names in the mapping is not an error, it is a 400. So the table below
 * is the whole surface, hand-copied from the mapping rather than read back from it (reading it back would only
 * prove that a test can read), and the codes deliberately answered by the default branch each carry the
 * reason they are flattened. A new member with no row here reddens the size assertion; a new member that
 * quietly inherits 400 reddens this one.
 */
class ApiExceptionHandlerRefusalMatrixTest {

    /** code -> the status the operator gets. Hand-copied from {@code AdviceSupport.statusOf}. */
    private static final Map<ErrorCode, HttpStatus> EXPECTED = new LinkedHashMap<>();

    /**
     * Codes the advice does <em>not</em> name, each with why flattening it is the decided answer rather than an
     * oversight. Anything arriving here that is not on this list is the bug that was measured.
     */
    private static final Map<ErrorCode, String> FLATTENED_BY_DECISION = Map.of(
            ErrorCode.OK,
                    "not a refusal at all: it is the absence of one, and no code path hands it to this"
                            + " advice. Its row is here so that the table covers the enum, not because 400 is a decision"
                            + " about it",
            ErrorCode.INVALID_REQUEST, "the caller's to fix, and 400 is what says so",
            ErrorCode.UNAUTHORIZED,
                    "the platform says this to an agent, never the other way round, so it does"
                            + " not reach an operator's request at all (see the agent-side handling in"
                            + " AgentSessionHandler)",
            ErrorCode.UNSUPPORTED_PROTOCOL_VERSION,
                    "same direction as UNAUTHORIZED: this side refuses a"
                            + " handshake, so there is no transfer answer to map",
            ErrorCode.NOT_SUPPORTED,
                    "kept at 400 on purpose: the caller asked this fleet for something"
                            + " it does not do, which is a request to change, not a machine that is down");

    static {
        EXPECTED.put(ErrorCode.OK, HttpStatus.BAD_REQUEST);
        EXPECTED.put(ErrorCode.INVALID_REQUEST, HttpStatus.BAD_REQUEST);
        EXPECTED.put(ErrorCode.UNAUTHORIZED, HttpStatus.BAD_REQUEST);
        EXPECTED.put(ErrorCode.NOT_FOUND, HttpStatus.NOT_FOUND);
        EXPECTED.put(ErrorCode.NO_SUCH_FILE, HttpStatus.NOT_FOUND);
        EXPECTED.put(ErrorCode.CONFLICT, HttpStatus.CONFLICT);
        EXPECTED.put(ErrorCode.RATE_LIMITED, HttpStatus.TOO_MANY_REQUESTS);
        EXPECTED.put(ErrorCode.UNSUPPORTED_PROTOCOL_VERSION, HttpStatus.BAD_REQUEST);
        EXPECTED.put(ErrorCode.NOT_SUPPORTED, HttpStatus.BAD_REQUEST);
        EXPECTED.put(ErrorCode.TIMEOUT, HttpStatus.GATEWAY_TIMEOUT);
        EXPECTED.put(ErrorCode.CANCELLED, HttpStatus.CONFLICT);
        EXPECTED.put(ErrorCode.TOO_LARGE, HttpStatus.CONTENT_TOO_LARGE);
        EXPECTED.put(ErrorCode.INTERNAL, HttpStatus.BAD_GATEWAY);
    }

    @Test
    void everyRefusalCodeGetsExactlyThisHttpStatus() {
        List<String> wrong = new ArrayList<>();
        for (Map.Entry<ErrorCode, HttpStatus> row : EXPECTED.entrySet()) {
            ResponseEntity<ErrorView> answer =
                    new CommandExceptionHandler().refused(new FileTransferRejectedException(row.getKey(), "one file"));
            if (answer.getStatusCode() != row.getValue()) {
                wrong.add(row.getKey().name() + " expected " + row.getValue() + " but the advice answered "
                        + answer.getStatusCode());
            }
            assertEquals(
                    row.getKey().name() + ": one file",
                    answer.getBody().error(),
                    "the answer names the code, so a caller can tell which ceiling it hit");
        }
        assertTrue(
                wrong.isEmpty(),
                "these refusal codes do not arrive at the status this table decided:"
                        + wrong + "\nif one of them is new, it inherited the default branch (400) without anybody"
                        + " deciding that was the answer for it");
    }

    /**
     * The other half of the same claim: the codes that are <em>not</em> named in the mapping are exactly the
     * ones listed above with a reason. A new member arriving through the default branch makes this red even if
     * the table above is updated, because the reason has to be written down too.
     */
    @Test
    void theOnlyCodesAnsweredByTheDefaultBranchAreThese() {
        List<String> defaulted = new ArrayList<>();
        for (ErrorCode code : ErrorCode.values()) {
            if (new CommandExceptionHandler()
                            .refused(new FileTransferRejectedException(code, "x"))
                            .getStatusCode()
                    == HttpStatus.BAD_REQUEST) {
                defaulted.add(code.name());
            }
        }
        List<String> registered = new ArrayList<>(
                FLATTENED_BY_DECISION.keySet().stream().map(Enum::name).toList());
        Collections.sort(registered);
        assertEquals(
                registered,
                defaulted.stream().sorted().toList(),
                "these codes are flattened to 400; either each is a decided flattening (add it with its reason)"
                        + " or the mapping has to name it");
    }

    /**
     * Floor for the instrument: a table that silently stopped covering the enum would let both assertions
     * above pass on a subset.
     */
    @Test
    void theTableCoversTheWholeEnumAndTheFlatteningIsNotTheMajority() {
        System.out.println("[refusal-matrix] codes=" + ErrorCode.values().length + " rows=" + EXPECTED.size()
                + " named=" + (EXPECTED.size() - FLATTENED_BY_DECISION.size())
                + " flattened=" + new TreeSet<>(FLATTENED_BY_DECISION.keySet()));
        assertEquals(
                ErrorCode.values().length,
                EXPECTED.size(),
                "the table covers " + EXPECTED.size()
                        + " of " + ErrorCode.values().length + " refusal codes - a code with no row is a code nobody"
                        + " decided an answer for");
        assertTrue(
                EXPECTED.size() >= 12,
                "the table has " + EXPECTED.size() + " rows, below the 12 it was built"
                        + " against; the enum or the table has been trimmed and this test is reading the wrong thing");
        assertTrue(
                FLATTENED_BY_DECISION.size() < EXPECTED.size() / 2,
                "most of the enum is being answered by the"
                        + " default branch, which is not a mapping anyone can read as decided");
    }
}
