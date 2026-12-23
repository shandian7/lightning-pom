package com.lightningpom.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The five self-upgrade frames (M15-10): bounded ids, a bare package name, fixed key/signature widths. */
class AgentUpgradeProtocolTest {

    private static final String UPGRADE = "11111111-2222-3333-4444-555555555555";
    private static final String TRANSFER = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
    private static final OpaqueBytes SHA = OpaqueBytes.of(new byte[32]);
    private static final OpaqueBytes SIG = OpaqueBytes.of(new byte[64]);
    private static final OpaqueBytes KEY = OpaqueBytes.of(new byte[44]);

    private static AgentUpgradeOffer offer() {
        return new AgentUpgradeOffer(
                UPGRADE, TRANSFER, "lightningpom-agent-1.2.3.tar.gz", "1.2.3", 15_000_000, SHA, SIG, KEY);
    }

    @Test
    void anOfferCarriesTheDigestSignatureAndKeyCopy() {
        AgentUpgradeOffer offer = offer();
        assertEquals("1.2.3", offer.toVersion());
        assertEquals(32, offer.sha256().length());
        assertEquals(64, offer.signature().length());
        assertEquals(44, offer.publicKeyCopy().length());
    }

    @Test
    void thePackageNameIsABareFileName() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new AgentUpgradeOffer(UPGRADE, TRANSFER, "../escape.tar.gz", "1.2.3", 1, SHA, SIG, KEY));
        assertThrows(
                IllegalArgumentException.class,
                () -> new AgentUpgradeOffer(UPGRADE, TRANSFER, "sub/dir.tar.gz", "1.2.3", 1, SHA, SIG, KEY));
        assertThrows(
                IllegalArgumentException.class,
                () -> new AgentUpgradeOffer(UPGRADE, TRANSFER, "  ", "1.2.3", 1, SHA, SIG, KEY));
    }

    @Test
    void theVersionLooksLikeSemverAndTheIdsAreBounded() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new AgentUpgradeOffer(UPGRADE, TRANSFER, "p.tar.gz", "1.2", 1, SHA, SIG, KEY));
        assertThrows(
                IllegalArgumentException.class,
                () -> new AgentUpgradeOffer("not-an-id", TRANSFER, "p.tar.gz", "1.2.3", 1, SHA, SIG, KEY));
        assertThrows(
                IllegalArgumentException.class,
                () -> new AgentUpgradeOffer(UPGRADE, TRANSFER, "p.tar.gz", "1.2.3", 0, SHA, SIG, KEY));
    }

    @Test
    void theSignatureAndKeyCopyHaveFixedWidths() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new AgentUpgradeOffer(
                        UPGRADE, TRANSFER, "p.tar.gz", "1.2.3", 1, SHA, OpaqueBytes.of(new byte[63]), KEY));
        assertThrows(
                IllegalArgumentException.class,
                () -> new AgentUpgradeOffer(
                        UPGRADE, TRANSFER, "p.tar.gz", "1.2.3", 1, SHA, SIG, OpaqueBytes.of(new byte[43])));
        assertThrows(
                IllegalArgumentException.class,
                () -> new AgentUpgradeOffer(
                        UPGRADE, TRANSFER, "p.tar.gz", "1.2.3", 1, OpaqueBytes.of(new byte[31]), SIG, KEY));
    }

    @Test
    void theAcksAndReportCarryTheirPhaseAndReason() {
        assertTrue(AgentUpgradeOfferAck.accept(UPGRADE).accepted());
        assertFalse(AgentUpgradeOfferAck.refuse(UPGRADE, "no local anchor").accepted());
        assertEquals(
                "no local anchor",
                AgentUpgradeOfferAck.refuse(UPGRADE, "no local anchor").reason());
        assertEquals("", AgentUpgradeOfferAck.accept(UPGRADE).reason());

        assertEquals(
                AgentUpgradePhase.STAGED, AgentUpgradeReport.staged(UPGRADE).phase());
        assertEquals(
                AgentUpgradePhase.ROLLED_BACK,
                new AgentUpgradeReport(UPGRADE, AgentUpgradePhase.ROLLED_BACK, "permission denied").phase());

        assertTrue(AgentUpgradeApplyAck.exiting(UPGRADE).accepted());
        assertFalse(AgentUpgradeApplyAck.refuse(UPGRADE, "helper write failed").accepted());
        assertEquals(UPGRADE, new AgentUpgradeApply(UPGRADE).upgradeId());
    }

    @Test
    void aReasonIsBoundedAndControlFree() {
        assertThrows(IllegalArgumentException.class, () -> AgentUpgradeOfferAck.refuse(UPGRADE, "x".repeat(257)));
        assertThrows(IllegalArgumentException.class, () -> AgentUpgradeOfferAck.refuse(UPGRADE, "bad\u0000reason"));
        assertThrows(NullPointerException.class, () -> new AgentUpgradeReport(UPGRADE, null, ""));
    }
}
