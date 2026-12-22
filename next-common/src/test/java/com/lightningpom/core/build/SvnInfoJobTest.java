package com.lightningpom.core.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SvnInfoJobTest {

    @Test
    void aPollJobCarriesTheRefTheSecretAndTheAnchorWithoutPrintingThem() {
        String pem = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n";
        SvnInfoJob job =
                new SvnInfoJob("https://svn.example.com/acme/trunk", "42", "svn-ops", "s3cret", null, pem, 15_000);

        assertEquals("42", job.effectiveRevision());
        assertEquals(pem, job.trustAnchor());
        assertTrue(job.toString().contains("trustAnchor=configured"));
        assertFalse(job.toString().contains("s3cret"), "the credential is not in a printed poll");
        assertFalse(job.toString().contains("BEGIN CERTIFICATE"), "the PEM is not printed whole");

        SvnInfoJob head = new SvnInfoJob("svn://host/repo", null, null, null, null, null, 10_000);
        assertEquals("HEAD", head.effectiveRevision());
        assertTrue(head.toString().contains("trustAnchor=none"));
        assertNull(head.trustAnchor());
    }

    @Test
    void theUrlSchemesAndTheirCredentialRuleAreEnforced() {
        assertThrows(IllegalArgumentException.class, () -> job("file:///repo"));
        assertThrows(IllegalArgumentException.class, () -> job("https://u:p@host/repo"));
        assertThrows(IllegalArgumentException.class, () -> job("svn+ssh://u:p@host/repo"));
        assertEquals("svn+ssh://u@host/repo", job("svn+ssh://u@host/repo").repositoryUrl());
    }

    @Test
    void theRevisionIsHeadOrADecimal() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnInfoJob("svn://host/repo", "main", null, null, null, null, 10_000));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnInfoJob("svn://host/repo", "1".repeat(19), null, null, null, null, 10_000));
    }

    @Test
    void theSecretsAreAtMostOneAndAPasswordNeedsAUser() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnInfoJob("svn://host/repo", null, "u", "p", "key", null, 10_000));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnInfoJob("svn://host/repo", null, null, "p", null, null, 10_000));
        assertEquals("key", new SvnInfoJob("svn+ssh://u@host/repo", null, "u", null, "key", null, 10_000).privateKey());
    }

    @Test
    void theAnchorAndTheTimeoutKeepTheirCeilings() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnInfoJob(
                        "svn://host/repo",
                        null,
                        null,
                        null,
                        null,
                        "x".repeat(SvnInfoJob.MAX_TRUST_ANCHOR_CHARS + 1),
                        10_000));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnInfoJob(
                        "svn://host/repo", null, null, null, null, null, SvnInfoJob.MIN_TIMEOUT_MILLIS - 1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnInfoJob(
                        "svn://host/repo", null, null, null, null, null, SvnInfoJob.MAX_TIMEOUT_MILLIS + 1));
    }

    private static SvnInfoJob job(String url) {
        return new SvnInfoJob(url, null, null, null, null, null, 10_000);
    }
}
