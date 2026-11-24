package com.lightningpom.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/**
 * The svn client answers "1" for almost every failure; the code inside its message is the only fact that
 * separates a refused credential from a forbidden path or an unreachable host. These tests pin the three
 * mappings the build end and the poll's answer promised (M13b-4).
 */
class SvnFailureClassifierTest {

    @Test
    void aRefusedCredentialIsAnAuthenticationFailure() {
        assertEquals(
                SvnFailureClassifier.AUTH_FAILED,
                SvnFailureClassifier.classify("svn: E170001: Authentication required for '/acme/trunk'"));
        assertEquals(
                SvnFailureClassifier.AUTH_FAILED,
                SvnFailureClassifier.classify("svn: E215004: No more credentials or we tried too many times"));
    }

    @Test
    void aForbiddenPathIsItsOwnReason() {
        assertEquals(
                SvnFailureClassifier.FORBIDDEN,
                SvnFailureClassifier.classify("svn: E175013: Access to '/svn/acme/trunk' forbidden"));
    }

    @Test
    void anUnreachableOrUntrustedServerIsUnavailable() {
        assertEquals(
                SvnFailureClassifier.UNAVAILABLE,
                SvnFailureClassifier.classify("svn: E170013: Unable to connect to a repository at URL\n"
                        + "svn: E670002: Name or service not known"));
        assertEquals(
                SvnFailureClassifier.UNAVAILABLE,
                SvnFailureClassifier.classify("svn: E230001: Server SSL certificate verification failed"));
        assertEquals(
                SvnFailureClassifier.UNAVAILABLE, SvnFailureClassifier.classify("svn: E000111: Connection refused"));
    }

    @Test
    void aCredentialWrappedInAConnectionMessageStaysACredentialFailure() {
        assertEquals(
                SvnFailureClassifier.AUTH_FAILED,
                SvnFailureClassifier.classify("svn: E170013: Unable to connect to a repository at URL\n"
                        + "svn: E170001: Authorization failed"));
    }

    @Test
    void anythingElseStaysAGenericFailure() {
        assertNull(SvnFailureClassifier.classify("svn: E160006: No such revision 99"));
        assertNull(SvnFailureClassifier.classify(""));
        assertNull(SvnFailureClassifier.classify(null));
    }
}
