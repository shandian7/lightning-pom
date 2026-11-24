package com.lightningpom.controlplane.controller;

import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ReadAuditChainUseCase;
import com.lightningpom.core.usecase.VerifyAuditChainUseCase;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The audit trail, with the hashes still in the response.
 *
 * <p>A caller can recompute the chain from what this returns without trusting the server to have
 * checked it, which is the whole point of storing hashes in the first place: verification is supposed
 * to be possible for someone who does not control the database.
 */
@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {

    private final ReadAuditChainUseCase readChain;
    private final VerifyAuditChainUseCase verifyChain;

    public AuditController(ReadAuditChainUseCase readChain, VerifyAuditChainUseCase verifyChain) {
        this.readChain = readChain;
        this.verifyChain = verifyChain;
    }

    @GetMapping
    public AuditPage read(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(defaultValue = "0") long afterSeq,
            @RequestParam(defaultValue = "100") int limit) {
        ReadAuditChainUseCase.AuditReading reading = readChain.read(caller, caller.tenant(), afterSeq, limit);

        return new AuditPage(
                reading.entries().stream().map(AuditEntry::of).toList(),
                reading.intact(),
                reading.brokenAtSeq(),
                reading.possiblyMore());
    }

    /**
     * Whole-chain verification. {@code complete=false} means the walk stopped at its cap, so a caller
     * reading this endpoint can tell "verified and intact" apart from "verified as far as we got".
     */
    @GetMapping("/health")
    public AuditHealth health(@AuthenticationPrincipal Principal caller) {
        VerifyAuditChainUseCase.AuditHealth health = verifyChain.verify(caller, caller.tenant());

        return new AuditHealth(health.events(), health.intact(), health.brokenAtSeq(), health.complete());
    }

    /**
     * The newest events in the tenant the caller stands in, newest first, in one request.
     *
     * <p>{@code GET /api/v1/audit} starts at {@code seq} 1 and only walks forward, so asking it for the last
     * page costs one round trip per page before it — on a tenant with a long chain that is not an endpoint an
     * operator can use to answer "who did I suspend". The cursor here points backwards: pass the oldest
     * {@code seq} of the page you are holding to get the page before it, and leave {@code beforeSeq} out to
     * start at the newest record there is.
     */
    @GetMapping("/tail")
    public AuditTailPage tail(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(defaultValue = Long.MAX_VALUE + "") long beforeSeq,
            @RequestParam(defaultValue = "100") int limit) {
        ReadAuditChainUseCase.AuditTail reading = readChain.tail(caller, caller.tenant(), beforeSeq, limit);

        return new AuditTailPage(
                reading.entries().stream().map(AuditEntry::of).toList(),
                reading.intact(),
                reading.brokenAtSeq(),
                reading.hasOlder());
    }

    public record AuditTailPage(List<AuditEntry> entries, boolean intact, Long brokenAtSeq, boolean hasOlder) {}

    public record AuditHealth(long events, boolean intact, Long brokenAtSeq, boolean complete) {}

    public record AuditPage(List<AuditEntry> entries, boolean intact, Long brokenAtSeq, boolean possiblyMore) {}

    public record AuditEntry(
            long seq,
            String id,
            long occurredAtEpochMillis,
            String actor,
            String action,
            String target,
            String detail,
            String hash,
            String prevHash) {

        static AuditEntry of(AuditChainEntry entry) {
            return new AuditEntry(
                    entry.seq(),
                    entry.event().id().toString(),
                    entry.event().occurredAt().toEpochMilli(),
                    entry.event().actor(),
                    entry.event().action(),
                    entry.event().target(),
                    entry.event().detail(),
                    entry.hash(),
                    entry.prevHash());
        }
    }
}
