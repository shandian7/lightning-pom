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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.usecase.ListAssetFilesUseCase;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * A use case that runs something on a customer machine through a gateway and then books the act with a unit
 * of work has a hole the chain check cannot see: when the bookkeeping transaction rolls back, the side
 * effect stands while the sequence number and the head roll away together, and every integrity query still
 * reports zero gaps. {@link AuditGapCounter} is the only honest evidence such a loss can leave, so every
 * use case of that shape has to carry one - the same rule {@code 3e1d8ae} introduced for dispatch, pinned
 * here so the next long-task use case cannot be added without answering it.
 *
 * <p>The reading is from bytecode fields, the same instrument the authorization inventory uses: a class
 * "acts through a gateway" when it holds a field whose type is a gateway port (or {@code DispatchCommandUseCase},
 * the one collaborator that carries a gateway for it), and "books afterwards" when it holds a
 * {@link UnitOfWork}. A class without the counter must be exempted below, and each exemption is a claim
 * about that class's body that reading the named file can falsify.
 */
class AuditGapInventoryTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .withImportOption(new ImportOption.DoNotIncludePackageInfos())
            .importPackages("com.lightningpom");

    private static final String USE_CASE_PACKAGE = "com.lightningpom.core.usecase";

    /** Use cases with the gateway-then-bookkeeping shape whose answer is deliberately not the counter. */
    private static final Map<String, String> EXEMPTED = new LinkedHashMap<>(Map.of(
            "OpenDockerExecUseCase",
                    "on a rolled-back append the just-opened session is closed and the failure rethrown"
                            + " (see its open(): try { unitOfWork.run(audit) } catch { exec.close(); throw }) - no"
                            + " unaudited session survives, which is a stricter answer than counting the loss.",
            "RevokeAgentUseCase",
                    "the unit of work commits before the gateway is touched: a failed bookkeeping leaves the"
                            + " machine untouched, and the disconnect afterwards is a notification about a row"
                            + " that is already on the chain, not an act that needs its own audit.",
            "CreateServiceUseCase",
                    "the unit of work commits the row and its chain event before the definition is delivered; a"
                            + " rolled-back append never reaches the gateway, and a delivery that fails afterwards"
                            + " leaves a row the reconcile re-sends - the same commit-first shape as the revoke above.",
            "UpdateServiceUseCase",
                    "the same commit-first shape as the create: the edit and its event are one unit of work, and"
                            + " the definition frame is sent only after it commits, so a lost audit cannot hide an"
                            + " edit the machine already received.",
            "DeleteServiceUseCase",
                    "the same commit-first shape: the definition row, its runtime mirror and the delete event"
                            + " commit together, and the forget frame is best-effort afterwards - the row is already"
                            + " gone and the next reconcile tells the machine.",
            "ScriptRunStarter",
                    "the unit of work only inserts the queued command-run row (and runs the caller's own"
                            + " in-transaction link) before dispatch is submitted to a worker; the script-run row"
                            + " and its audit event are booked in RunScriptUseCase.recordScriptRun, which owns the"
                            + " AuditGapCounter and ticks it on rollback. A rolled-back start dispatches nothing."));

    @Test
    void everyGatewayBackedUseCaseThatBooksAfterwardsCarriesTheGapCounter() {
        for (JavaClass useCase : useCaseClasses()) {
            if (useCase.isNestedClass() || useCase.isInterface()) {
                continue;
            }
            boolean actsThroughGateway = hasFieldOfType(useCase, "Gateway")
                    || hasFieldOfExactType(useCase, DispatchCommandUseCase.class.getName());
            boolean booksWithUnitOfWork = hasFieldOfExactType(useCase, UnitOfWork.class.getName());
            if (!(actsThroughGateway && booksWithUnitOfWork)) {
                continue;
            }
            boolean carriesCounter = hasFieldOfExactType(useCase, AuditGapCounter.class.getName());
            if (carriesCounter) {
                assertFalse(
                        EXEMPTED.containsKey(useCase.getSimpleName()),
                        useCase.getSimpleName() + " carries the counter and its exemption is stale: "
                                + EXEMPTED.get(useCase.getSimpleName()));
                continue;
            }
            String claim = EXEMPTED.get(useCase.getSimpleName());
            assertTrue(
                    claim != null,
                    useCase.getSimpleName()
                            + " acts through a gateway and books with a unit of work, but holds no"
                            + " AuditGapCounter. Either inject the counter and tick it on the rolled-back"
                            + " append (the shape DispatchCommandUseTest keeps), or add an exemption that names"
                            + " what its own body does instead - a claim reading the class can falsify.");
        }
    }

    /** The ruler itself: if these two are ever misread, the rule above judges nothing. */
    @Test
    void theRulerSeesGatewayBackedBookkeepersAndOnlyThem() {
        JavaClass dispatch = CLASSES.get(DispatchCommandUseCase.class);
        assertTrue(hasFieldOfType(dispatch, "Gateway"), "dispatch holds CommandGateway");
        assertTrue(hasFieldOfExactType(dispatch, UnitOfWork.class.getName()), "dispatch holds UnitOfWork");
        assertTrue(
                hasFieldOfExactType(dispatch, AuditGapCounter.class.getName()),
                "dispatch carries the counter, so the rule's positive path is reachable");

        JavaClass listFiles = CLASSES.get(ListAssetFilesUseCase.class);
        assertTrue(
                hasFieldOfType(listFiles, "Gateway") && !hasFieldOfExactType(listFiles, UnitOfWork.class.getName()),
                "a pure read holds a gateway but no unit of work, so the rule must not judge it");

        for (String exempted : EXEMPTED.keySet()) {
            Optional<JavaClass> claimed = useCaseClasses().stream()
                    .filter(candidate -> candidate.getSimpleName().equals(exempted))
                    .findFirst();
            assertTrue(
                    claimed.isPresent(),
                    "exemption '" + exempted + "' names no class in any core use-case package"
                            + " - a stale exemption is a rule that pretends to answer for nobody");
        }
    }

    /** Every service now owns its use cases under its own {@code *core.usecase} package. */
    private static List<JavaClass> useCaseClasses() {
        return CLASSES.stream()
                .filter(clazz -> isUseCasePackage(clazz.getPackageName()))
                .toList();
    }

    private static boolean isUseCasePackage(String pkg) {
        return pkg.equals(USE_CASE_PACKAGE) || pkg.endsWith(".core.usecase");
    }

    private static boolean hasFieldOfType(JavaClass owner, String simpleNameSuffix) {
        return owner.getFields().stream()
                .map(JavaField::getRawType)
                .map(JavaClass::getSimpleName)
                .anyMatch(name -> name.endsWith(simpleNameSuffix));
    }

    private static boolean hasFieldOfExactType(JavaClass owner, String typeName) {
        return owner.getFields().stream()
                .map(JavaField::getRawType)
                .map(JavaClass::getName)
                .anyMatch(name -> name.equals(typeName));
    }
}
