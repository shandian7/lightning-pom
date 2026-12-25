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

import com.lightningpom.protocol.MsgType;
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
 * Every wire discriminator is read by both ends, or is on this list with a reason.
 *
 * <p>{@code ProtocolWireInventoryTest} asks whether a contract <em>record</em> is built by anybody. This asks the
 * other half of one conversation: a frame needs a discriminator that the receiving end actually branches on.
 * A member of {@code MsgType} that only one side ever names is a frame one end can send and the other end will
 * walk past in its default branch — the failure is silent in exactly the way an unwired payload is, and a
 * half-wired new frame is the ordinary way that happens.
 *
 * <p>Reads are taken from bytecode, and a switch over an enum counts: {@code case HELLO ->} compiles to a
 * synthetic switch-map that field-accesses {@code MsgType.HELLO}, so both spellings arrive as the same access.
 * That matters — the first attempt at this question grepped source for {@code MsgType} plus a member name and concluded that no
 * receiver ever read any discriminator, which said more about the ruler than about the code.
 *
 * <p>Both directions are asserted: an unread discriminator outside the reserved list fails, and a reserved one
 * that <em>gains</em> a reader fails too, because at that point the reservation note is the lie.
 */
class MsgTypeReaderInventoryTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .withImportOption(new ImportOption.DoNotIncludePackageInfos())
            .importPackages("com.lightningpom");

    /** The contract naming its own members is not a user of them. */
    private static final String CONTRACT_PACKAGE = "com.lightningpom.protocol";

    /** Everything else on the platform side: its adapters, its session, its controllers, its use cases. */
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

    /**
     * Names that still have a branch on both sides, with the side that lacks one and why. Empty since the
     * interactive-exec control plane landed: the platform sends OPEN/INPUT/CLOSE/CANCEL and reads OUTPUT/EXIT, so
     * both ends name every discriminator. A new half-wired frame is what this list is for.
     */
    private static final Map<String, String> RESERVED = Map.of();

    /**
     * Floors for the measuring instrument, so a broken scan cannot pass as a clean contract. Measured against
     * this tree when the reader inventory landed: all 18 discriminators are read by both ends, over 60 field
     * accesses. The floors stay where they were - they name a broken ruler, not today's count.
     */
    private static final int DISCRIMINATORS_READ_FLOOR = 16;

    private static final int ACCESS_FLOOR = 50;

    @Test
    void everyDiscriminatorIsReadByBothEndsOrReserved() {
        Map<String, Set<String>> readers = readersBySide();
        List<String> oneSided = new ArrayList<>();
        for (MsgType type : MsgType.values()) {
            Set<String> sides = readers.getOrDefault(type.name(), Set.of());
            if (sides.size() < 2 && !RESERVED.containsKey(type.name())) {
                oneSided.add(type.name() + " read only by " + new TreeSet<>(sides));
            }
        }
        assertTrue(
                oneSided.isEmpty(),
                "these wire discriminators are named by one end only, so one end can send"
                        + " them and the other has no branch that would notice: " + oneSided
                        + "\n"
                        + "if one is deliberately unwired, add it to RESERVED naming the side that lacks the branch"
                        + " and where the feature it stands for lives instead");
    }

    @Test
    void reservedDiscriminatorsStillHaveNoReaderOnTheReservedSide() {
        Map<String, Set<String>> readers = readersBySide();
        List<String> nowWired = new ArrayList<>();
        for (Map.Entry<String, String> reserved : RESERVED.entrySet()) {
            Set<String> sides = readers.getOrDefault(reserved.getKey(), Set.of());
            if (sides.size() >= 2) {
                nowWired.add(reserved.getKey() + " is now read by " + new TreeSet<>(sides));
            }
        }
        assertTrue(
                nowWired.isEmpty(),
                "these reserved discriminators are now read by both ends, so the"
                        + " reservation note is stale and has to be replaced by the wiring it describes: " + nowWired);
    }

    @Test
    void theScanSeesBothSidesAndTheWholeEnum() {
        Map<String, Set<String>> readers = readersBySide();
        int accesses = discriminatorReads().size();
        Set<String> sidesSeen = new TreeSet<>();
        readers.values().forEach(sidesSeen::addAll);
        System.out.println("[msgtype] members=" + MsgType.values().length + " discriminatorsRead="
                + readers.size() + " accesses=" + accesses + " reserved=" + RESERVED.size()
                + " sides=" + sidesSeen);
        assertTrue(
                readers.size() >= DISCRIMINATORS_READ_FLOOR,
                "the scan attributes reads to " + readers.size()
                        + " discriminators, below the floor of " + DISCRIMINATORS_READ_FLOOR
                        + " it was built against - the"
                        + " measuring instrument has a problem, not the protocol");
        assertTrue(
                accesses >= ACCESS_FLOOR,
                "the scan found " + accesses + " reads of discriminator constants," + " below the floor of "
                        + ACCESS_FLOOR + ", so reads are being missed rather than absent");
        assertTrue(
                sidesSeen.containsAll(List.of("agent", "platform")),
                "the scan saw sides " + sidesSeen
                        + "; both ends have to be represented before either can be called missing");
    }

    /** discriminator name -> the sides ("agent" / "platform") that field-access it. */
    private static Map<String, Set<String>> readersBySide() {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (String read : discriminatorReads()) {
            int split = read.indexOf('#');
            out.computeIfAbsent(read.substring(split + 1), _ -> new LinkedHashSet<>())
                    .add(read.substring(0, split));
        }
        return out;
    }

    /** every read of a {@code MsgType} constant by a class outside the contract, spelled {@code side#NAME}. */
    private static List<String> discriminatorReads() {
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
                if (!access.getTarget().getOwner().getFullName().equals(MsgType.class.getName())) {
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
