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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.identity.core.identity.AccountPolicy;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The bound a writer clamps to, compared with the width each dialect's migration actually declares.
 *
 * <p>A companion rule caught one word spelled in several languages; this is the same question asked of lengths.
 * It exists because of a measured defect: four use cases each carried their own copy of {@code 2_000} - the
 * audit column's width - and clipped text with it before writing <em>the chain</em>, while the same text went
 * unclipped into {@code file_transfer}, whose text columns MySQL declares as {@code VARCHAR(512)}. SQLite
 * leaves {@code cancel_requested} as bare {@code TEXT} and does not enforce widths at all, so the long cancel
 * reason of an operator, or a customer machine's long refusal text, failed on the cluster delivery and
 * succeeded on the standalone one (measured 2026-11-04: {@code Data truncation: Data too long for column
 * 'cancel_requested'} and the same for {@code detail}).
 *
 * <p>Why the claim lives here rather than only in the suite: the TCK case is what reproduces
 * the failure, and on a machine with no server it skips visibly. Comparing numbers needs no engine, so this
 * runs in every build and on either delivery.
 */
class RowTextWidthInventoryTest {

    /** One bound per sink: the row's text and the chain's detail. */
    private static final Pattern VARCHAR =
            Pattern.compile("\\b(\\w+)\\s+VARCHAR\\((\\d+)\\)", Pattern.CASE_INSENSITIVE);

    private static final Pattern UNWIDTHED = Pattern.compile("\\b(\\w+)\\s+TEXT\\b", Pattern.CASE_INSENSITIVE);

    @Test
    void everyClippedStringFitsEveryWidthSomebodyDeclared() {
        List<String> tooWide = new ArrayList<>();
        for (String dialect : List.of("mysql", "sqlite")) {
            check(tooWide, dialect, "V1__baseline.sql", "detail", AuditEvent.MAX_DETAIL_CHARS, "audit_event.detail");
            check(
                    tooWide,
                    dialect,
                    "V6__file_transfer.sql",
                    "detail",
                    TransferLedger.MAX_ROW_TEXT_CHARS,
                    "file_transfer.detail");
            check(
                    tooWide,
                    dialect,
                    "V7__transfer_cancel_request.sql",
                    "cancel_requested",
                    TransferLedger.MAX_ROW_TEXT_CHARS,
                    "file_transfer.cancel_requested");
        }
        assertTrue(
                tooWide.isEmpty(),
                "these bounds are wider than the column they are written into, which"
                        + " MySQL's strict mode answers by refusing the row (and the chain event rolls back with it):"
                        + " " + tooWide);
    }

    /**
     * One constant serves both ledger columns, so the widths that exist have to agree - and where a dialect
     * declares no width at all, that is recorded rather than skipped: it is exactly why the clip has to
     * happen in the code and not in whichever engine happens to be underneath.
     */
    @Test
    void everyDeclaredLedgerWidthIsTheOneBoundThisConstantAssumes() {
        List<String> declared = new ArrayList<>();
        List<String> unbounded = new ArrayList<>();
        for (String dialect : List.of("mysql", "sqlite")) {
            for (String[] column : List.of(
                    new String[] {"V6__file_transfer.sql", "detail"},
                    new String[] {"V7__transfer_cancel_request.sql", "cancel_requested"})) {
                String label = dialect + "." + column[1];
                OptionalInt width = width(dialect, column[0], column[1]);
                if (width.isPresent()) {
                    declared.add(label + "=" + width.getAsInt());
                } else {
                    unbounded.add(label + "=" + describe(dialect, column[0], column[1]));
                }
            }
        }
        System.out.println("[ledger-widths] declared=" + declared + " unbounded=" + unbounded);
        long distinct = declared.stream()
                .map(part -> part.substring(part.indexOf('=') + 1))
                .distinct()
                .count();
        assertEquals(
                1, distinct, "one constant bounds both ledger columns, but the declarations differ:" + " " + declared);
        assertEquals(
                TransferLedger.MAX_ROW_TEXT_CHARS,
                Integer.parseInt(
                        declared.getFirst().substring(declared.getFirst().indexOf('=') + 1)),
                "the bound is " + TransferLedger.MAX_ROW_TEXT_CHARS
                        + " while the columns are declared as " + declared + " - the clip and the column have to move"
                        + " together, and the unbounded ones (" + unbounded + ") are why the clip belongs in the code"
                        + " rather than in whichever engine happens to be underneath");
        assertTrue(
                unbounded.contains("sqlite.cancel_requested=TEXT"),
                "SQLite leaving a ledger column"
                        + " unbounded is the asymmetry this class documents; if it changed, the reading below does too:"
                        + " " + unbounded);
    }

    /**
     * The machine name travels further than the operator's form: it is stored on the enrollment code (V1) and
     * copied from there onto the roster row when the machine joins (V2). Both are VARCHAR(64), so one bound has
     * to satisfy both - and the version string, which arrives in the joining machine's own body, has its own
     * VARCHAR(32). Measured the same way as the ledger pair above: MySQL refused all three over-long values,
     * SQLite stored every one of them.
     */
    @Test
    void theAgentNameAndVersionBoundsFitEveryColumnTheyLandIn() {
        for (String dialect : List.of("mysql", "sqlite")) {
            int rosterName = width(dialect, "V2__agent.sql", "name").getAsInt();
            int codeName = width(dialect, "V1__baseline.sql", "agent_name").getAsInt();
            int version = width(dialect, "V2__agent.sql", "agent_version").getAsInt();
            assertTrue(
                    AgentRecord.MAX_NAME_CHARS <= Math.min(rosterName, codeName),
                    dialect + ": the machine name is bounded at " + AgentRecord.MAX_NAME_CHARS + " but the"
                            + " columns it lands in are " + rosterName + " (agent.name) and " + codeName
                            + " (enrollment_code.agent_name)");
            assertTrue(
                    AgentRecord.MAX_VERSION_CHARS <= version,
                    dialect + ": the version a machine reports"
                            + " itself is bounded at " + AgentRecord.MAX_VERSION_CHARS + " while agent.agent_version is"
                            + " VARCHAR(" + version + ")");
            assertEquals(
                    64,
                    rosterName,
                    dialect + ": agent.name is no longer 64 - the bound in AgentRecord has"
                            + " to move with it, or the refusal starts contradicting the column");
            assertEquals(
                    64,
                    codeName,
                    dialect + ": enrollment_code.agent_name is no longer 64, so the single"
                            + " name bound needs re-reading");
            assertEquals(32, version, dialect + ": agent.agent_version is no longer 32 - same reason");
        }
    }

    /**
     * The two display-name columns are the operator's own text — a tenant's name and a person's name — and both
     * declare VARCHAR(128) in both dialects, so one rule has to satisfy both. Measured 2026-11-05 on a real
     * server: a 200-character name is refused outright and takes the account row and its chain event with it,
     * while SQLite stores all 200. The 128-character case is the interesting half: MySQL counts characters in
     * utf8mb4, not bytes, so a name written in Chinese fits at exactly the bound the Java check enforces.
     */
    @Test
    void theDisplayNameBoundFitsBothColumnsThatCarryIt() {
        for (String dialect : List.of("mysql", "sqlite")) {
            int tenantName = width(dialect, "V1__baseline.sql", "display_name").getAsInt();
            int accountName = width(dialect, "V3__identity.sql", "display_name").getAsInt();
            assertTrue(
                    AccountPolicy.MAX_DISPLAY_NAME_CHARS <= Math.min(tenantName, accountName),
                    dialect + ": the display name is bounded at " + AccountPolicy.MAX_DISPLAY_NAME_CHARS
                            + " but the columns it lands in are " + tenantName + " (tenant.display_name) and "
                            + accountName + " (app_user.display_name)");
            assertEquals(
                    tenantName,
                    accountName,
                    dialect + ": the two display-name columns no longer agree," + " and one constant bounds both");
            assertEquals(
                    128,
                    tenantName,
                    dialect + ": tenant.display_name is no longer 128 - the bound in"
                            + " AccountPolicy has to move with it, or the refusal starts contradicting the column");
        }
    }

    /**
     * The asset form's own bounds, each checked against the column it lands in. The host key fingerprint is the
     * one that will grow if the format ever changes, so its bound and column move together here rather than in
     * a comment beside the record.
     */
    @Test
    void theAssetBoundsFitTheColumnsTheyLandIn() {
        for (String dialect : List.of("mysql", "sqlite")) {
            int name = width(dialect, "V14__asset.sql", "name").getAsInt();
            int host = width(dialect, "V14__asset.sql", "host").getAsInt();
            int username = width(dialect, "V14__asset.sql", "username").getAsInt();
            int remark = width(dialect, "V14__asset.sql", "remark").getAsInt();
            int fingerprint =
                    width(dialect, "V14__asset.sql", "host_key_fingerprint").getAsInt();

            assertTrue(
                    Asset.MAX_NAME_CHARS <= name,
                    dialect + ": asset.name is " + name + " wide while the" + " record refuses names over "
                            + Asset.MAX_NAME_CHARS);
            assertTrue(
                    Asset.MAX_HOST_CHARS <= host,
                    dialect + ": asset.host is " + host + " wide while the" + " record refuses hosts over "
                            + Asset.MAX_HOST_CHARS);
            assertTrue(
                    Asset.MAX_USERNAME_CHARS <= username,
                    dialect + ": asset.username is " + username + " wide while the record refuses usernames over "
                            + Asset.MAX_USERNAME_CHARS);
            assertTrue(
                    Asset.MAX_REMARK_CHARS <= remark,
                    dialect + ": asset.remark is " + remark + " wide while" + " the record refuses remarks over "
                            + Asset.MAX_REMARK_CHARS);
            assertTrue(
                    Asset.MAX_FINGERPRINT_CHARS <= fingerprint,
                    dialect + ": asset.host_key_fingerprint is "
                            + fingerprint + " wide while the record refuses fingerprints over "
                            + Asset.MAX_FINGERPRINT_CHARS);
            assertEquals(
                    128, name, dialect + ": asset.name is no longer 128 - the bound in Asset has to move" + " with it");
            assertEquals(255, host, dialect + ": asset.host is no longer 255 - same reason");
            assertEquals(128, username, dialect + ": asset.username is no longer 128 - same reason");
            assertEquals(512, remark, dialect + ": asset.remark is no longer 512 - same reason");
            assertEquals(128, fingerprint, dialect + ": asset.host_key_fingerprint is no longer 128 - same reason");
        }
    }

    @Test
    void theScanReadsTheRealMigrations() {
        List<String> seen = new ArrayList<>();
        for (String dialect : List.of("mysql", "sqlite")) {
            seen.add(dialect + ".audit_event.detail=" + describe(dialect, "V1__baseline.sql", "detail"));
            seen.add(dialect + ".file_transfer.detail=" + describe(dialect, "V6__file_transfer.sql", "detail"));
            seen.add(dialect + ".file_transfer.cancel_requested="
                    + describe(dialect, "V7__transfer_cancel_request.sql", "cancel_requested"));
            seen.add(dialect + ".tenant.display_name=" + describe(dialect, "V1__baseline.sql", "display_name"));
            seen.add(dialect + ".app_user.display_name=" + describe(dialect, "V3__identity.sql", "display_name"));
        }
        System.out.println("[widths] " + seen + " bounds{chain=" + AuditEvent.MAX_DETAIL_CHARS + ",row="
                + TransferLedger.MAX_ROW_TEXT_CHARS + ",name=" + AgentRecord.MAX_NAME_CHARS
                + ",version=" + AgentRecord.MAX_VERSION_CHARS + ",display="
                + AccountPolicy.MAX_DISPLAY_NAME_CHARS + "}");
        assertEquals(
                10,
                seen.size(),
                "the scan read " + seen.size() + " column declarations instead of 10 - a"
                        + " migration moved or renamed, not a width problem");
        assertTrue(
                seen.stream().anyMatch(line -> line.contains("cancel_requested=TEXT")),
                "SQLite's cancel_requested is expected to declare no width (" + seen + ") - if that changed,"
                        + " the asymmetry this class documents has changed with it");
    }

    private static void check(
            List<String> tooWide, String dialect, String migration, String column, int bound, String label) {
        OptionalInt declared = width(dialect, migration, column);
        if (declared.isPresent() && bound > declared.getAsInt()) {
            tooWide.add(label + " bound=" + bound + " > VARCHAR(" + declared.getAsInt() + ") in " + dialect);
        }
    }

    /** The declared shape of a column: either its width or the fact that the dialect leaves it unbounded. */
    private static String describe(String dialect, String migration, String column) {
        OptionalInt declared = width(dialect, migration, column);
        if (declared.isPresent()) {
            return String.valueOf(declared.getAsInt());
        }
        String sql = resource("db/migration/" + dialect + "/" + migration);
        for (String line : sql.split("\n")) {
            Matcher m = UNWIDTHED.matcher(line);
            while (m.find()) {
                if (m.group(1).equalsIgnoreCase(column)) {
                    return "TEXT";
                }
            }
        }
        throw new AssertionError("column " + column + " is declared with neither VARCHAR nor TEXT in " + dialect + "/"
                + migration + " - the scan cannot tell what bounds it");
    }

    private static OptionalInt width(String dialect, String migration, String column) {
        String sql = resource("db/migration/" + dialect + "/" + migration);
        for (String line : sql.split("\n")) {
            Matcher m = VARCHAR.matcher(line);
            while (m.find()) {
                if (m.group(1).equalsIgnoreCase(column)) {
                    return OptionalInt.of(Integer.parseInt(m.group(2)));
                }
            }
        }
        return OptionalInt.empty();
    }

    private static String resource(String path) {
        try (InputStream in = RowTextWidthInventoryTest.class.getClassLoader().getResourceAsStream(path)) {
            assertTrue(in != null, "cannot read " + path + " from the classpath");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException lost) {
            throw new IllegalStateException("cannot read " + path, lost);
        }
    }
}
