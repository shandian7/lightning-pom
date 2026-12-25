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

import com.lightningpom.core.usecase.OpsSummary;
import com.lightningpom.core.usecase.ReadOpsSummaryUseCase;
import com.lightningpom.gateway.controlplane.controller.OpsController;
import com.lightningpom.gateway.controlplane.controller.OpsView;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The two operator-facing read views, pinned key by key.
 *
 * <p>An earlier audit measured this same gap on the configuration surface — the delivered YAML had ten keys and
 * the note named two of them — and a follow-up found one the code read while neither YAML nor the note
 * mentioned it at all. This is the read side of the same question, with the honest split: the big page
 * <em>was</em> already listed key by key in the public API contract, while the machine page was described
 * only by rules — which keys it happens to answer with, including whether it carries {@code complete},
 * {@code judged} and {@code flags} the same way, was nowhere. So the note gained the missing table and this
 * class keeps both from drifting away from the code.
 *
 * <p>One of my own measurements nearly "fixed" the half that was already right: the grep looking for keys the
 * note named matched {@code [a-z]+[A-Z][a-zA-Z]*}, so five perfectly documented single-word keys
 * ({@code members}, {@code agents}, {@code complete}, {@code judged}, {@code flags}) looked undocumented.
 * Same lesson as the port-wiring and error-code inventories: confirm what the ruler is measuring before publishing what it
 * counted.
 *
 * <p>The tables below are hand-copied, not read back from the records: reading them back would only prove a
 * test can read. What they buy is the direction that cannot be inferred from the code — a new key on either
 * page has to be named here, in the note, and with a stated 口径, or this fails.
 *
 * <p>Both tables are compared against the <em>controller's</em> views, not the use case's records, and the
 * difference is the whole reason this class was rewritten. A count once reached the core records, three
 * documents named it as a field an operator receives, and the HTTP boundary quietly dropped it — while this
 * class stayed green, because it was reflecting the side that had the key. The operator-facing view is the
 * one the wire serialises, so that is the one inventoried here; two further assertions pin the boundary
 * itself, in the direction the tables cannot see: whatever the core computes must arrive, and the only key
 * the boundary may add is the request parameter it echoes back.
 */
class OpsSurfaceInventoryTest {

    /** The one key the HTTP boundary adds on its own: the request parameter, echoed back. */
    private static final String ECHOED_PARAMETER = "staleMinutes";

    /** The big page: every key the operator gets, with what it counts. */
    private static final Map<String, String> SUMMARY = Map.ofEntries(
            Map.entry("staleMinutes", "the staleness window this read was asked for, echoed back"),
            Map.entry("members", "how many accounts hold a role in this tenant"),
            Map.entry("activeOwners", "how many of them are OWNER and can still sign in"),
            Map.entry("cannotSignIn", "accounts in this tenant that are suspended"),
            Map.entry("owingPasswordChange", "accounts still using the password somebody else typed for them"),
            Map.entry("agents", "machines on this tenant's roster"),
            Map.entry("revokedAgents", "roster entries retired but still visible"),
            Map.entry("staleAgents", "machines nobody has heard from in a while, revoked included"),
            Map.entry("neverSeenAgents", "machines that have never heartbeated since enrollment"),
            Map.entry(
                    "heartbeatStaleAgents",
                    "machines that did heartbeat and have since gone silent; revoked machines excluded"),
            Map.entry("inFlightTransfers", "transfers the ledger still thinks are running"),
            Map.entry("cancelRequestedTransfers", "in-flight rows with an instruction left on them"),
            Map.entry("stalledInFlightTransfers", "in-flight rows whose bytes have not moved recently"),
            Map.entry("expiredAbortInstructions", "filed stop instructions this instance's last prune dropped"),
            Map.entry("auditGaps", "audit rows this instance lost since startup; the chain check cannot see them"),
            Map.entry("complete", "whether the window was read whole; false means the counts are floors"),
            Map.entry("judged", "whether a ceiling was supplied at all"),
            Map.entry("flags", "which ceilings were exceeded, in the caller's own units"));

    /** The machine page: the same transport counts, with the roster half deliberately missing. */
    private static final Map<String, String> WATCH = Map.ofEntries(
            Map.entry("staleMinutes", "the staleness window this read was asked for, echoed back"),
            Map.entry("agents", "machines on this tenant's roster"),
            Map.entry("revokedAgents", "roster entries retired but still visible"),
            Map.entry("staleAgents", "machines nobody has heard from in a while"),
            Map.entry("inFlightTransfers", "transfers the ledger still thinks are running"),
            Map.entry("cancelRequestedTransfers", "in-flight rows with an instruction left on them"),
            Map.entry("stalledInFlightTransfers", "in-flight rows whose bytes have not moved recently"),
            Map.entry("expiredAbortInstructions", "filed stop instructions this instance's last prune dropped"),
            Map.entry("auditGaps", "audit rows this instance lost since startup; the chain check cannot see them"),
            Map.entry("complete", "whether the window was read whole; false means the counts are floors"),
            Map.entry("judged", "whether a ceiling was supplied at all"),
            Map.entry("flags", "which ceilings were exceeded, in the caller's own units"));

    @Test
    void theSummaryPageEmitsExactlyTheseKeys() {
        Set<String> emitted = keys(OpsView.class);
        assertEquals(
                names(SUMMARY),
                emitted,
                "these keys are on the page but not in the inventory (so nobody"
                        + " wrote down what one of them counts): " + difference(emitted, names(SUMMARY))
                        + "\nthese are in the inventory but no longer on the page (so the note and this table describe"
                        + " a shape the product does not have): " + difference(names(SUMMARY), emitted)
                        + "\nupdate this inventory in the same change");
    }

    @Test
    void theWatchPageEmitsExactlyTheseKeysAndNothingOfTheRoster() {
        Set<String> emitted = keys(OpsController.WatchView.class);
        assertEquals(
                names(WATCH),
                emitted,
                "the machine page gained or lost a key without the inventory" + " noticing: " + emitted
                        + "\nupdate this inventory in the same change");
        List<String> roster = List.of("members", "activeOwners", "cannotSignIn", "owingPasswordChange");
        Set<String> leaked = roster.stream().filter(emitted::contains).collect(Collectors.toCollection(TreeSet::new));
        assertTrue(
                leaked.isEmpty(),
                "the page built for a monitoring process now carries the roster ("
                        + leaked
                        + ") - that is a privacy question for a human reviewer,"
                        + " and it is not this class's to answer by omission");
    }

    /**
     * The direction the tables cannot see: a count the core computes that nobody has documented yet. The wire
     * and the hand-copied table would both lack it, so the inventory above stays green while the product
     * answers a number no note explains. The opposite direction — a documented key the wire forgot to send —
     * is the inventory's own job now that it reads the controller's views.
     */
    @Test
    void theSummaryBoundaryDropsNoCountTheCoreComputed() {
        Set<String> computed = keys(OpsSummary.class);
        Set<String> arrived = keys(OpsView.class);
        assertEquals(
                withEcho(computed),
                arrived,
                "the big page and the counts behind it disagree: computed"
                        + " but never sent " + difference(computed, arrived) + ", sent without being computed "
                        + difference(arrived, withEcho(computed)) + " - the boundary may echo " + ECHOED_PARAMETER
                        + " back and add nothing else");
    }

    /** The same boundary on the route a monitoring process polls, which is the one nobody reads by eye. */
    @Test
    void theWatchBoundaryDropsNoCountTheCoreComputed() {
        Set<String> computed = keys(ReadOpsSummaryUseCase.OpsWatch.class);
        Set<String> arrived = keys(OpsController.WatchView.class);
        assertEquals(
                withEcho(computed),
                arrived,
                "the machine page and the counts behind it disagree: computed"
                        + " but never sent " + difference(computed, arrived) + ", sent without being computed "
                        + difference(arrived, withEcho(computed)) + " - the boundary may echo " + ECHOED_PARAMETER
                        + " back and add nothing else");
    }

    /**
     * Floors for the instrument: a reflection call that read the wrong class would report no keys and let
     * both assertions above compare two empty sets.
     */
    @Test
    void theScanReadsBothViewsAndTheMachinePageIsTheSmallerOne() {
        Set<String> summary = keys(OpsView.class);
        Set<String> watch = keys(OpsController.WatchView.class);
        System.out.println("[ops-surface] summary=" + summary.size() + " watch=" + watch.size()
                + " summaryCore=" + keys(OpsSummary.class).size()
                + " watchCore=" + keys(ReadOpsSummaryUseCase.OpsWatch.class).size()
                + " watchIsSubset=" + summary.containsAll(watch));
        assertTrue(
                summary.size() >= 15,
                "read " + summary.size() + " keys off the summary wire view, below the"
                        + " 15 it was built against - the instrument is broken, not the page");
        assertTrue(
                watch.size() >= 11,
                "read " + watch.size() + " keys off the watch wire view, below the 11 it" + " was built against");
        assertTrue(
                summary.containsAll(watch) && watch.size() < summary.size(),
                "the machine page is supposed"
                        + " to be the big page minus the roster, so its keys have to be a strict subset; got summary="
                        + new TreeSet<>(summary) + " watch=" + new TreeSet<>(watch));
    }

    private static Set<String> withEcho(Set<String> computed) {
        Set<String> expected = new TreeSet<>(computed);
        expected.add(ECHOED_PARAMETER);
        return expected;
    }

    private static Set<String> keys(Class<?> view) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        collectKeys(view, out);
        return out;
    }

    private static void collectKeys(Class<?> type, LinkedHashSet<String> out) {
        for (RecordComponent component : type.getRecordComponents()) {
            Class<?> raw = component.getType();
            boolean unwrapped = Arrays.stream(component.getAnnotations())
                    .anyMatch(a -> a.annotationType().getSimpleName().equals("JsonUnwrapped"));
            boolean group = raw.getPackageName().endsWith(".controlplane.api.groups")
                    || raw.getPackageName().equals("com.lightningpom.controlplane.api.groups")
                    || raw.getSimpleName().startsWith("OpsSummaryCounts")
                    || raw.getSimpleName().startsWith("OpsSummaryTransfers")
                    || raw.getSimpleName().startsWith("OpsSummaryFlags");
            if (raw.isRecord() && (unwrapped || group)) {
                collectKeys(raw, out);
            } else {
                out.add(component.getName());
            }
        }
    }

    private static Set<String> names(Map<String, String> table) {
        return new TreeSet<>(table.keySet());
    }

    private static Set<String> difference(Set<String> from, Set<String> minus) {
        return from.stream().filter(k -> !minus.contains(k)).collect(Collectors.toCollection(TreeSet::new));
    }
}
