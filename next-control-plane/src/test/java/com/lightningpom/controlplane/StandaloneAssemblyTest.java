package com.lightningpom.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.TransferLedger;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Guards the standalone delivery promise. A class-level rule cannot catch a bean definition that
 * points at a cloud adapter, so the assembled context itself is asserted here.
 *
 * <p>It assembles a servlet context rather than {@code NONE}: the security chain needs
 * {@code HttpSecurity}, and a control plane that starts without one is not a delivery anyone runs.
 */
@SpringBootTest
@Tag("standalone-delivery")
class StandaloneAssemblyTest {

    /** Random per run: the file outlives the context, so a fixed name would carry the previous run's rows into this one. */
    private static final String DATABASE = "target/assembly-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private ApplicationContext context;

    @Test
    void contextAssembles() {
        assertThat(context.getBeanDefinitionNames()).isNotEmpty();
    }

    @Test
    void noAlibabaBeansAreAssembled() {
        List<String> cloudBeanTypes = Arrays.stream(context.getBeanDefinitionNames())
                .map(name -> context.getType(name))
                .filter(type -> type != null)
                .map(Class::getName)
                .filter(type -> type.startsWith("com.alibaba"))
                .toList();

        assertThat(cloudBeanTypes).isEmpty();
    }

    /**
     * The profile choice is asserted through the assembled graph, because that is the only place it
     * exists: a rule over source files cannot tell which adapter a delivery actually wires. The
     * implementation is named rather than imported deliberately — this test has to compile in the
     * cluster build too, and there the class is not on the classpath at all, which is the guarantee.
     */
    @Test
    void theStandaloneDeliveryCountsFailedLoginsInMemory() {
        LoginThrottle throttle = context.getBean(LoginThrottle.class);

        assertThat(throttle.getClass().getName())
                .isEqualTo("com.lightningpom.infra.standalone.throttle.InMemoryLoginThrottle");
    }

    /**
     * Same rule, same reason, for the transfer ledger: one instance holds the socket, so a restart costs
     * the ability to say "one is in flight right now" and nothing that the audit chain does not already
     * hold. Naming the class as a string keeps this compiling in the cluster build, where the class is not
     * on the classpath — which is the actual guarantee.
     */
    @Test
    void theStandaloneDeliveryTracksTransfersInMemory() {
        TransferLedger ledger = context.getBean(TransferLedger.class);

        assertThat(ledger.getClass().getName())
                .isEqualTo("com.lightningpom.infra.standalone.transfer.InMemoryTransferLedger");
    }

    /**
     * The abort inbox on the same rule, named as a string for the same reason: a cluster must not be able to
     * pick up the memory adapter by accident, and this delivery has one instance to serve itself.
     */
    @Test
    void theStandaloneDeliveryFilesAbortInstructionsInMemory() {
        CommandAbortStore store = context.getBean(CommandAbortStore.class);

        assertThat(store.getClass().getName())
                .isEqualTo("com.lightningpom.infra.standalone.abort.InMemoryCommandAbortStore");
    }

    @Test
    void theStandaloneDeliveryMirrorsRunningCommandsInMemory() {
        RunningCommandStore store = context.getBean(RunningCommandStore.class);

        assertThat(store.getClass().getName())
                .isEqualTo("com.lightningpom.infra.standalone.abort.InMemoryRunningCommandStore");
    }
}
