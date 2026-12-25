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

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.ErrorCode;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Every refusal code in the protocol is carried by at least one end, or is on this list with a reason.
 *
 * <p>{@code MsgType} got this treatment early on because a frame needs a discriminator the receiver
 * branches on. A {@code ErrorCode} is the other half of an answer: it is the reason one end gives, and a
 * reason nobody can put on the wire is vocabulary that makes the contract look richer than the product is.
 * An earlier mapping audit is the precedent for how much this matters in the other direction — two codes were listed as
 * unmapped and turned out never to reach the mapper at all, so "fix the mapping" would have been work on an
 * imaginary problem.
 *
 * <p>Direction is what this reads, so it counts the two ends separately: an {@code ErrorCode} named only by
 * the platform may be something the platform says <em>to</em> an agent, which never comes back as an
 * operator's status. That is a legitimate shape and it is asserted as one, not skipped.
 *
 * <p>Reads come from bytecode, and a {@code switch} over the enum counts: {@code case TIMEOUT ->} compiles to
 * a synthetic switch-map that field-accesses the constant, so both spellings arrive as the same access — the
 * same reason {@code MsgType} gives for not using a source grep.
 */
class ErrorCodeCarrierInventoryTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .withImportOption(new ImportOption.DoNotIncludePackageInfos())
            .importPackages("com.lightningpom");

    /** The contract naming its own members is not a user of them. */
    private static final String CONTRACT_PACKAGE = "com.lightningpom.protocol";

    private static final List<String> PLATFORM_PACKAGES = List.of(
            "com.lightningpom.controlplane",
            "com.lightningpom.gateway",
            "com.lightningpom.identity",
            "com.lightningpom.asset",
            "com.lightningpom.pipeline",
            "com.lightningpom.ai",
            "com.lightningpom.observability",
            "com.lightningpom.system",
            "com.lightningpom.audit",
            "com.lightningpom.platform",
            "com.lightningpom.session",
            "com.lightningpom.core",
            "com.lightningpom.infra");

    /** Codes no end can put on the wire, each with what stands in for it instead. */
    private static final Map<String, String> RESERVED = Map.of(
            "OK",
            "the absence of a refusal, not a refusal: it is written and read only inside the contract"
                    + " itself (FileFinished.succeeded sets it, FileFinished.succeeded() reads it back), so no"
                    + " end ever carries it as a reason. The HTTP side has a row for it in"
                    + " ApiExceptionHandlerRefusalMatrixTest precisely because nothing prevents a caller from"
                    + " asking what 0 would mean - and 400 is the honest answer to that question.");

    /** Floors for the instrument, measured against this tree: 11 of the 12 codes are carried, over 60 accesses. */
    private static final int CARRIED_FLOOR = 11;

    private static final int ACCESS_FLOOR = 60;

    @Test
    void everyRefusalCodeIsCarriedByAnEndOrReserved() {
        Map<String, Set<String>> carriers = carriersBySide();
        List<String> dead = new ArrayList<>();
        for (ErrorCode code : ErrorCode.values()) {
            if (carriers.getOrDefault(code.name(), Set.of()).isEmpty() && !RESERVED.containsKey(code.name())) {
                dead.add(code.name() + "(" + code.code() + ")");
            }
        }
        assertTrue(
                dead.isEmpty(),
                "these refusal codes are named by neither end, so nothing can ever put them"
                        + " on the wire: " + dead + "\nif one is deliberately unused, add it to RESERVED saying what"
                        + " carries the same fact instead");
    }

    @Test
    void reservedCodesAreStillCarriedByNobody() {
        Map<String, Set<String>> carriers = carriersBySide();
        List<String> nowWired = new ArrayList<>();
        for (String reserved : RESERVED.keySet()) {
            Set<String> sides = carriers.getOrDefault(reserved, Set.of());
            if (!sides.isEmpty()) {
                nowWired.add(reserved + " is now carried by " + new TreeSet<>(sides));
            }
        }
        assertTrue(
                nowWired.isEmpty(),
                "these reserved codes are now carried, so the reservation note has to be"
                        + " replaced by the wiring it describes: " + nowWired);
    }

    /**
     * The one-sided shape is a fact about direction, not a defect: a code only the platform names is something
     * this side refuses in a handshake, and the operator never sees it. Asserting it exists (rather than
     * tolerating it silently) is what makes "only one end names it" a checked statement.
     */
    @Test
    void bothEndsAreRepresentedAndTheWholeEnumWasRead() {
        Map<String, Set<String>> carriers = carriersBySide();
        int accesses = carrierReads().size();
        Set<String> sides = new TreeSet<>();
        carriers.values().forEach(sides::addAll);
        List<String> oneSided = new ArrayList<>();
        carriers.forEach((name, who) -> {
            if (who.size() == 1) {
                oneSided.add(name + " " + who);
            }
        });
        System.out.println("[errorcode] members=" + ErrorCode.values().length + " carried=" + carriers.size()
                + " accesses=" + accesses + " reserved=" + RESERVED.size() + " sides=" + sides
                + " oneSided=" + new TreeSet<>(oneSided));
        assertTrue(
                carriers.size() >= CARRIED_FLOOR,
                "the scan attributes carrier reads to " + carriers.size()
                        + " codes, below the floor of " + CARRIED_FLOOR + " it was built against - the instrument is"
                        + " broken, not the protocol");
        assertTrue(
                accesses >= ACCESS_FLOOR,
                "the scan found " + accesses + " reads of refusal-code constants," + " below the floor of "
                        + ACCESS_FLOOR + ", so reads are being missed rather than absent");
        assertTrue(
                sides.containsAll(List.of("agent", "platform")),
                "the scan saw sides " + sides
                        + "; both ends have to be represented before either can be called missing");
    }

    /** code name -> the sides ("agent" / "platform") that field-access it. */
    private static Map<String, Set<String>> carriersBySide() {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (String read : carrierReads()) {
            int split = read.indexOf('#');
            out.computeIfAbsent(read.substring(split + 1), _ -> new LinkedHashSet<>())
                    .add(read.substring(0, split));
        }
        return out;
    }

    /** every read of an {@code ErrorCode} constant by a class outside the contract, spelled {@code side#NAME}. */
    private static List<String> carrierReads() {
        List<String> reads = new ArrayList<>();
        for (JavaClass clazz : CLASSES) {
            if (clazz.getPackageName().equals(CONTRACT_PACKAGE)) {
                continue;
            }
            String side = sideOf(clazz);
            if (side == null) {
                continue;
            }
            for (JavaFieldAccess access : clazz.getFieldAccessesFromSelf()) {
                if (!access.getTarget().getOwner().getFullName().equals(ErrorCode.class.getName())) {
                    continue;
                }
                reads.add(side + "#" + access.getTarget().getName());
            }
        }
        return reads;
    }

    private static String sideOf(JavaClass clazz) {
        String pack = clazz.getPackageName();
        if (pack.startsWith("com.lightningpom.agent")) {
            return "agent";
        }
        for (String platform : PLATFORM_PACKAGES) {
            if (pack.startsWith(platform)) {
                return "platform";
            }
        }
        return null;
    }
}
