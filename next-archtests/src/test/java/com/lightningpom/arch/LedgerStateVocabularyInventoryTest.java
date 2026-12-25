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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.protocol.FileDirection;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The ledger's state vocabulary, compared across the four places it exists.
 *
 * <p>An earlier rule sorted out that a hard-coded list can be either a scan's input or a claim about an engine,
 * and that the two look identical while failing in opposite directions. This is that distinction applied to
 * one column, because {@code file_transfer.state} is spelled in four independent languages that only agree
 * by somebody's care:
 *
 * <ol><li>the Java enum {@code TransferLedger.State}, which decides what the code can ask for;</li>
 * <li>string literals baked into the adapter's SQL — {@code ... AND state = 'IN_FLIGHT'} — which are the
 * condition every in-flight guard rests on;</li>
 * <li>the column's declared width in both dialects' migration, which decides whether a name even fits;</li>
 * <li>the shared suite, which decides whether a state has ever been exercised on a real engine.</li></ol>
 *
 * <p>A drift between 1 and 2 is the nastiest of these because it is silent in the direction that matters: a
 * guard whose literal no longer matches the enum updates zero rows, so "only a transfer still in flight can
 * report progress" and "only the owner's in-flight row can be cancelled" stop
 * being guards and become refusals that look like successes elsewhere. Between 1 and 3 the failure is loud
 * but late — at the first insert on a real database.
 *
 * <p>What constrains the domain is the migrations themselves: since the dialect-convergence change both dialects put a
 * {@code CHECK} over {@code state} <em>and</em> over {@code direction}, the same way V3 did for the three
 * identity columns, so an out-of-domain value is refused at the write instead of being readable only by
 * throwing. The reader still converts with {@code State.valueOf(row.getString("state"))}, and that copy of the
 * vocabulary is compared against the DDL here in both directions, because a second copy that nobody checks is
 * how the four spellings in this note became a problem in the first place.
 */
class LedgerStateVocabularyInventoryTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .withImportOption(new ImportOption.DoNotIncludePackageInfos())
            .importPackages("com.lightningpom");

    private static final Pattern GUARD = Pattern.compile("state\\s*=\\s*'([A-Z_]+)'");
    private static final Pattern WIDTH = Pattern.compile("\\bstate\\s+VARCHAR\\((\\d+)\\)", Pattern.CASE_INSENSITIVE);

    /** The suite that every adapter has to pass; a state it never touches has never been run on an engine. */
    private static final String SUITE = "com.lightningpom.platform.tck.TransferLedgerTck";

    /** The nested enum's bytecode name - what an access to one of its constants is attributed to. */
    private static final String STATE_CLASS = "com.lightningpom.core.port.TransferLedger$State";

    @Test
    void everyStateLiteralInTheSqlIsAnEnumMember() {
        Set<String> literals = stateLiterals();
        Set<String> declared = stateNames();
        List<String> foreign = new ArrayList<>();
        for (String literal : literals) {
            if (!declared.contains(literal)) {
                foreign.add(literal);
            }
        }
        assertTrue(
                foreign.isEmpty(),
                "these state literals in the adapter's SQL are not members of "
                        + TransferLedger.State.class.getSimpleName() + ": " + foreign
                        + " - a guard whose literal does not match the enum updates zero rows, which reads as"
                        + " \"refused\" to nobody and silently stops being a guard");
    }

    @Test
    void theDeclaredColumnWidthFitsEveryStateName() {
        int longest = 0;
        String longestName = "";
        for (String name : stateNames()) {
            if (name.length() > longest) {
                longest = name.length();
                longestName = name;
            }
        }
        for (String dialect : List.of("mysql", "sqlite")) {
            int width = declaredWidth(dialect);
            assertTrue(
                    longest <= width,
                    "the state column in " + dialect + " is VARCHAR(" + width
                            + ") while " + longestName + " is " + longest + " characters - the write would be"
                            + " truncated or refused on that engine at the first transfer that reaches this state");
        }
    }

    @Test
    void everyStateIsExercisedByTheSharedSuite() {
        Set<String> exercised = suiteStates();
        List<String> unexercised = new ArrayList<>();
        for (String name : stateNames()) {
            if (!exercised.contains(name)) {
                unexercised.add(name);
            }
        }
        assertTrue(
                unexercised.isEmpty(),
                "these states are never named by the shared suite: " + unexercised
                        + " - so no engine has ever been asked to hold one, and the adapters' equivalence for them is"
                        + " assumed rather than checked (compare " + SUITE + "'s other rows)");
    }

    /**
     * The claim about what the dialects now do. Until that convergence this said the opposite - "neither dialect
     * constrains" - and its message asked whoever added a {@code CHECK} to come and say which gate answers an
     * out-of-domain row. That question is answered here: the write refuses, so the reader is not the decision
     * point any more, and the refusal is tested on both engines by {@code FileTransferDomainConstraintTest} and
     * its InnoDB twin rather than asserted from this file.
     *
     * <p>What this claim adds on purpose is the comparison. A {@code CHECK} list is a second copy of the same
     * vocabulary - the shape the companion width rule named as the reason four spellings were worth one inventory - so the
     * list is read off the migration and required to equal the enum, in both directions: widening the enum
     * without the DDL reddens here, and so does naming a value in DDL that no enum constant produces.
     */
    @Test
    void bothDialectsConstrainBothColumnsAndTheirListsMatchTheEnums() {
        for (String dialect : List.of("mysql", "sqlite")) {
            String sql = migration(dialect, "V6__file_transfer.sql") + migration(dialect, "V11__transfer_domain.sql");
            for (Map.Entry<String, Set<String>> column : domains().entrySet()) {
                Matcher declared = Pattern.compile(
                                "CHECK\\s*\\(\\s*" + column.getKey() + "\\s+IN\\s*\\(([^)]*)\\)",
                                Pattern.CASE_INSENSITIVE)
                        .matcher(sql);
                assertTrue(
                        declared.find(),
                        dialect + "'s migrations declare no CHECK over " + column.getKey()
                                + ", so an out-of-domain row is readable again and the request that lists it answers 400"
                                + " while quoting an enum constant nobody sent");
                Set<String> listed = new LinkedHashSet<>();
                for (String one : declared.group(1).split(",")) {
                    listed.add(one.trim().replace("'", ""));
                }
                assertEquals(
                        column.getValue(),
                        listed,
                        "the " + dialect + " CHECK list for " + column.getKey()
                                + " reads " + listed + " while the enum declares " + column.getValue()
                                + " - this is a second copy of that vocabulary, so it is compared, not trusted."
                                + " Renaming a constant is three versions, not one (HANDOFF §6, decided 2026-11-07):"
                                + " widen the list together with the new constant, rewrite the rows, then narrow the"
                                + " list and delete the old one - so a list running ahead of the enum is drift here on"
                                + " purpose, not a compatibility window");
            }
        }
        assertTrue(
                readsStateValueOf(),
                "the JDBC adapter no longer converts the column with"
                        + " State.valueOf(...); the engine refuses the write now, and if the conversion moved again the"
                        + " question of who answers an unreadable row has to be re-argued rather than inherited here");
    }

    /** The two enum columns of this table, each with the values its Java enum declares today. */
    private static Map<String, Set<String>> domains() {
        Set<String> directions = new LinkedHashSet<>();
        for (FileDirection direction : FileDirection.values()) {
            directions.add(direction.name());
        }
        return Map.of("state", stateNames(), "direction", directions);
    }

    @Test
    void theScanSeesTheWholeVocabulary() {
        Set<String> literals = stateLiterals();
        Set<String> exercised = suiteStates();
        System.out.println("[state] members=" + stateNames().size() + " literals=" + literals
                + " mysqlWidth=" + declaredWidth("mysql") + " sqliteWidth=" + declaredWidth("sqlite")
                + " suiteStates=" + new TreeSet<>(exercised));
        assertTrue(
                stateNames().size() >= 4,
                "read " + stateNames().size() + " states off the enum, below the 4"
                        + " this inventory was built against - the instrument is broken, not the ledger");
        assertFalse(
                literals.isEmpty(),
                "the scan found no state literal in the adapter's SQL at all, which"
                        + " means the guards are gone or the scan is reading the wrong class");
        assertTrue(
                suiteWasBuilt(),
                "the walk did not find " + SUITE + " in any built module - these readings"
                        + " are from an unbuilt tree, so run a full build (mvn verify) before trusting them");
        assertTrue(
                exercised.size() >= 4,
                "the suite names " + exercised.size() + " states, below the 4 it"
                        + " covers today; a scan that sees fewer than that is not seeing the suite");
    }

    private static Set<String> stateNames() {
        Set<String> out = new LinkedHashSet<>();
        for (TransferLedger.State state : TransferLedger.State.values()) {
            out.add(state.name());
        }
        return out;
    }

    /**
     * Every {@code state = 'X'} literal in the adapter's SQL, read off the compiled class rather than the
     * source file: the statements are static String fields, so this is the same artifact the driver sends.
     */
    private static Set<String> stateLiterals() {
        Set<String> out = new TreeSet<>();
        for (Field field : adapterClass().getDeclaredFields()) {
            if (field.getType() != String.class || !Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            try {
                field.setAccessible(true);
                Matcher m = GUARD.matcher((String) field.get(null));
                while (m.find()) {
                    out.add(m.group(1));
                }
            } catch (IllegalAccessException | NullPointerException unreadable) {
                throw new IllegalStateException("cannot read the SQL constants of the adapter", unreadable);
            }
        }
        return out;
    }

    private static Class<?> adapterClass() {
        try {
            return Class.forName("com.lightningpom.platform.infra.jdbc.transfer.JdbcTransferLedger");
        } catch (ClassNotFoundException absent) {
            throw new IllegalStateException(
                    "the JDBC ledger adapter is not on this classpath, so the state"
                            + " guards this inventory compares cannot be read",
                    absent);
        }
    }

    /**
     * States the shared suite names, read from its bytecode rather than from a copied list.
     *
     * <p>The suite ships as <em>main</em> code of another module and is deliberately not on this module's
     * classpath - the adapter-conformance inventory measured that adding it breaks the shared layering rule, so it reads the build
     * output from disk instead, and a missing build says so rather than reporting "the suite names nothing".
     */
    private static Set<String> suiteStates() {
        Set<String> out = new TreeSet<>();
        for (JavaClass clazz : BUILT) {
            if (!clazz.getName().equals(SUITE)) {
                continue;
            }
            for (JavaFieldAccess access : clazz.getFieldAccessesFromSelf()) {
                if (access.getTarget().getOwner().getFullName().equals(STATE_CLASS)) {
                    out.add(access.getTarget().getName());
                }
            }
        }
        return out;
    }

    /** Whether the walk found the suite at all - the difference between "names nothing" and "read nothing". */
    private static boolean suiteWasBuilt() {
        for (JavaClass clazz : BUILT) {
            if (clazz.getName().equals(SUITE)) {
                return true;
            }
        }
        return false;
    }

    private static final JavaClasses BUILT = new ClassFileImporter().importPaths(builtDirs("classes"));

    private static List<Path> builtDirs(String kind) {
        List<Path> dirs = new ArrayList<>();
        Path here = Path.of(System.getProperty("user.dir"));
        for (Path root : List.of(here, here.getParent())) {
            if (root == null || !Files.isDirectory(root)) {
                continue;
            }
            try (var children = Files.list(root)) {
                children.forEach(module -> {
                    Path built = module.resolve("target").resolve(kind);
                    if (Files.isDirectory(built)) {
                        dirs.add(built);
                    }
                });
            } catch (IOException unreadable) {
                throw new UncheckedIOException("cannot walk " + root, unreadable);
            }
            if (!dirs.isEmpty()) {
                break;
            }
        }
        return new ArrayList<>(new TreeSet<>(dirs));
    }

    private static int declaredWidth(String dialect) {
        Matcher m = WIDTH.matcher(migration(dialect, "V6__file_transfer.sql"));
        assertTrue(
                m.find(),
                "no VARCHAR width declared for state in " + dialect + "'s V6 - the scan expected"
                        + " the column to be a bounded string");
        return Integer.parseInt(m.group(1));
    }

    private static String migration(String dialect, String file) {
        String path = "db/migration/" + dialect + "/" + file;
        try (InputStream in =
                LedgerStateVocabularyInventoryTest.class.getClassLoader().getResourceAsStream(path)) {
            assertTrue(
                    in != null,
                    "cannot read " + path + " from the classpath; this inventory has to see"
                            + " both dialects to compare them");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException lost) {
            throw new IllegalStateException("cannot read " + path, lost);
        }
    }

    /** The adapter converts the column with {@code State.valueOf}; that is the gate this note describes. */
    private static boolean readsStateValueOf() {
        for (JavaClass clazz : CLASSES) {
            if (!clazz.getName().equals("com.lightningpom.platform.infra.jdbc.transfer.JdbcTransferLedger")) {
                continue;
            }
            return clazz.getMethodCallsFromSelf().stream()
                    .anyMatch(call -> call.getTarget().getName().equals("valueOf")
                            && call.getTarget().getOwner().isAssignableTo(TransferLedger.State.class));
        }
        return false;
    }
}
