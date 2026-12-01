package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.application.UsageStatsService;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ReadOpsSummaryUseCase;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The platform read about itself, in one call.
 *
 * <p>Everything here was reachable before as a separate request — the roster, the fleet, one machine's
 * transfers — which is exactly why it needed writing down: an operator answering "is this tenant healthy"
 * by hand is making four calls and holding four answers in their head, and the one question that matters
 * ({@code activeOwners == 0} while {@code agents > 0}) only appears when the numbers are put next to each
 * other.
 *
 * <p>{@code staleMinutes} is a parameter rather than a constant because "silent too long" is a property of the
 * deployment — a fleet that reconnects every night is not stale at twenty minutes, and a monitor scraping this
 * page every minute does not want a fifteen-minute window. Zero or a negative number is refused as a bad
 * request rather than silently read as "everything is stale", which would be the one answer that makes the
 * page look alarming for no reason.
 *
 * <p>{@code stalledMax} and {@code cancelRequestedMax} ask the page to judge its own counts, and they follow
 * the same rule: left out, nothing is judged ({@code judged=false}); passed, the ceilings are the caller's and
 * the broken ones come back in {@code flags}. A negative ceiling is a bad request, not a "never red" — the
 * difference between "I asked and it is clear" and "I did not ask" is the whole content of this parameter for
 * anybody wiring a monitor to it, and a default of zero here would let the platform decide what a tenant's
 * operator considers a problem.
 *
 * <p>{@code expiredAbortInstructions} is the one count here that is about this instance rather than about the
 * tenant: pruning rides on the next abort request, so a monitor reading one instance behind a load balancer
 * does not get the fleet's answer and has to read every instance.
 */
@RestController
@RequestMapping("/api/v1/ops")
public class OpsController {

    private final ReadOpsSummaryUseCase summary;
    private final UsageStatsService usage;
    private final Clock clock;

    public OpsController(ReadOpsSummaryUseCase summary, UsageStatsService usage, Clock clock) {
        this.summary = summary;
        this.usage = usage;
        this.clock = clock;
    }

    @GetMapping("/summary")
    public OpsView summary(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(defaultValue = "15") long staleMinutes,
            @RequestParam(required = false) Integer stalledMax,
            @RequestParam(required = false) Integer cancelRequestedMax) {
        Duration staleAfter = Duration.ofMinutes(staleMinutes);
        ReadOpsSummaryUseCase.OpsSummary counts = summary.read(
                caller, staleAfter, new ReadOpsSummaryUseCase.Limits(stalledMax, cancelRequestedMax), clock.instant());

        return new OpsView(
                staleMinutes,
                counts.members(),
                counts.activeOwners(),
                counts.cannotSignIn(),
                counts.owingPasswordChange(),
                counts.agents(),
                counts.revokedAgents(),
                counts.staleAgents(),
                counts.neverSeenAgents(),
                counts.heartbeatStaleAgents(),
                counts.inFlightTransfers(),
                counts.cancelRequestedTransfers(),
                counts.stalledInFlightTransfers(),
                counts.expiredAbortInstructions(),
                counts.auditGaps(),
                counts.complete(),
                counts.judged(),
                counts.flags());
    }

    /**
     * {@code judged} is the only field here that answers a question the counts cannot: an empty {@code flags}
     * means "asked and clear" when it is {@code true} and "nobody asked" when it is {@code false}. The
     * ceilings themselves are not echoed — the caller sent them, and a copy of a request parameter next to the
     * verdict derived from it is one more pair of fields that can drift apart.
     */
    /**
     * The same page for a process instead of a person, and a separate route rather than a {@code ?scope=}
     * switch on the existing one on purpose: the two answers to "who may read this" would then live in one
     * method, which is the shape this delivery keeps refusing — the grant differs by route, so the route is
     * where it is decided, once.
     *
     * <p>What is missing here is the point: no member, no owner count, no disabled account, nobody owing a
     * password change. A monitor asks whether bytes stopped moving, and answering that does not require being
     * told who administers the tenant. The verdict parameters behave exactly as they do above.
     */
    @GetMapping("/watch")
    public WatchView watch(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(defaultValue = "15") long staleMinutes,
            @RequestParam(required = false) Integer stalledMax,
            @RequestParam(required = false) Integer cancelRequestedMax) {
        ReadOpsSummaryUseCase.OpsWatch counts = summary.watch(
                caller,
                Duration.ofMinutes(staleMinutes),
                new ReadOpsSummaryUseCase.Limits(stalledMax, cancelRequestedMax),
                clock.instant());

        return new WatchView(
                staleMinutes,
                counts.agents(),
                counts.revokedAgents(),
                counts.staleAgents(),
                counts.inFlightTransfers(),
                counts.cancelRequestedTransfers(),
                counts.stalledInFlightTransfers(),
                counts.expiredAbortInstructions(),
                counts.auditGaps(),
                counts.complete(),
                counts.judged(),
                counts.flags());
    }

    /** Current tenant counts and a bounded daily timeline; a read-time aggregation, not a second counter table. */
    @GetMapping("/usage")
    public UsageStatsService.UsageView usage(
            @AuthenticationPrincipal Principal caller, @RequestParam(defaultValue = "30") int days) {
        return usage.read(caller, caller.tenant(), days, clock.instant());
    }

    /** Field names shared with {@link OpsView} so one dashboard does not learn two vocabularies for one fleet. */
    public record WatchView(
            long staleMinutes,
            int agents,
            int revokedAgents,
            int staleAgents,
            int inFlightTransfers,
            int cancelRequestedTransfers,
            int stalledInFlightTransfers,
            int expiredAbortInstructions,
            long auditGaps,
            boolean complete,
            boolean judged,
            List<String> flags) {}

    /**
     * {@code auditGaps} counts command results this instance ran but could not append to the chain. The
     * rollback took the sequence number and the head with it, so a chain integrity check reports zero gaps -
     * this number is the only place the loss is visible. Like {@code expiredAbortInstructions} it is
     * instance-local and resets on restart; a monitor behind a load balancer must read every instance.
     */
    public record OpsView(
            long staleMinutes,
            int members,
            int activeOwners,
            int cannotSignIn,
            int owingPasswordChange,
            int agents,
            int revokedAgents,
            int staleAgents,
            int neverSeenAgents,
            int heartbeatStaleAgents,
            int inFlightTransfers,
            int cancelRequestedTransfers,
            int stalledInFlightTransfers,
            int expiredAbortInstructions,
            long auditGaps,
            boolean complete,
            boolean judged,
            List<String> flags) {}
}
