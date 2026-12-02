package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.application.AuditAnchorScheduler;
import com.lightningpom.controlplane.application.UsageStatsService;
import com.lightningpom.controlplane.audit.DisabledAuditAnchorSink;
import com.lightningpom.controlplane.audit.FileAuditAnchorLog;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditAnchorKeeper;
import com.lightningpom.core.audit.AuditAnchorSink;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.ExpiredInstructionCounter;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.system.UsageStatsStore;
import com.lightningpom.core.usecase.ReadAuditChainUseCase;
import com.lightningpom.core.usecase.ReadOpsSummaryUseCase;
import com.lightningpom.core.usecase.VerifyAuditChainUseCase;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Reading the record back: the trail an operator audits, the verification that proves it has not
 * been rewritten, and the one summary that composes the platform's own counters.
 */
@Configuration(proxyBeanMethods = false)
public class AuditConfiguration {

    @Bean
    ReadAuditChainUseCase readAuditChainUseCase(AuditRecorder audit) {
        return new ReadAuditChainUseCase(audit);
    }

    /**
     * 500 per read and a 50 000 event cap: hashing that many is tens of milliseconds, and a trail
     * longer than the cap is a job rather than a request -- the endpoint reports
     * {@code complete=false} instead of pretending it finished.
     */
    @Bean
    VerifyAuditChainUseCase verifyAuditChainUseCase(AuditRecorder audit) {
        return new VerifyAuditChainUseCase(audit, 500, 50_000);
    }

    /**
     * One counter for the whole instance: the dispatch use case ticks it when bookkeeping rolls back, and
     * the operations page reads the same object. Two beans would report a gap nobody can see.
     */
    @Bean
    AuditGapCounter auditGapCounter() {
        return new AuditGapCounter();
    }

    /**
     * Anchors are off unless a directory is named. That is the conservative default on purpose - the product
     * does not start writing state beside the database because it can - and the scheduler says so at warning
     * level once per start rather than letting a deployment believe it is anchoring.
     */
    @Bean
    AuditAnchorSink auditAnchorSink(@Value("${lightningpom.audit.anchor-directory:}") String directory) {
        if (directory == null || directory.isBlank()) {
            return new DisabledAuditAnchorSink();
        }
        return new FileAuditAnchorLog(Path.of(directory));
    }

    @Bean
    AuditAnchorKeeper auditAnchorKeeper(AuditRecorder audit, AuditAnchorSink anchors) {
        return new AuditAnchorKeeper(audit, anchors);
    }

    @Bean
    AuditAnchorScheduler auditAnchorScheduler(
            TenantStore tenants, AuditAnchorKeeper keeper, AuditAnchorSink anchors, Clock clock) {
        return new AuditAnchorScheduler(tenants, keeper, anchors, clock);
    }

    /**
     * The platform's own state as one read. It composes three ports that already exist and adds no fact to
     * any of them, which is the point: the numbers were only ever reachable one at a time.
     */
    @Bean
    UsageStatsService usageStatsService(UsageStatsStore store) {
        return new UsageStatsService(store);
    }

    @Bean
    ReadOpsSummaryUseCase readOpsSummaryUseCase(
            UserStore users,
            AgentStore agents,
            TransferLedger ledger,
            ExpiredInstructionCounter expiredInstructions,
            AuditGapCounter auditGaps) {
        return new ReadOpsSummaryUseCase(users, agents, ledger, expiredInstructions, auditGaps);
    }
}
