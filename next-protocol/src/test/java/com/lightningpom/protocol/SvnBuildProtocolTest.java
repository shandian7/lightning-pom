package com.lightningpom.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class SvnBuildProtocolTest {

    private static final String CONFIG_ID = "3f2b8c1e-9d4a-4e7f-8a1b-2c3d4e5f6a7b";

    @Test
    void theFrameCarriesTheRevisionAndRedactsTheCredential() {
        SvnBuildOpen frame = new SvnBuildOpen(
                "r1",
                CONFIG_ID,
                7,
                "svn+ssh://Deploy@svn.example.com/acme/trunk",
                "42",
                new BuildAuth("svn-ops", "s3cret", null),
                "mvn -B package",
                SvnBuildOpen.DEFAULT_TIMEOUT_MILLIS,
                List.of("target/app.jar"),
                14);

        assertEquals("42", frame.revision());
        assertEquals("mvn -B package", frame.buildCommand());
        assertFalse(frame.toString().contains("s3cret"));
        assertNull(new SvnBuildOpen("r1", CONFIG_ID, 1, "svn://host/repo", null, null, "true", 60_000).revision());
    }

    @Test
    void theUrlSchemesAndCredentialRuleAreEnforcedAtTheFrame() {
        assertThrows(IllegalArgumentException.class, () -> open("file:///repo"));
        assertThrows(IllegalArgumentException.class, () -> open("ftp://host/repo"));
        assertThrows(IllegalArgumentException.class, () -> open("https://u:p@host/repo"));
        assertThrows(IllegalArgumentException.class, () -> open("svn+ssh://u:p@host/repo"));
        assertEquals("https://host/repo", open("https://host/repo").repositoryUrl());
        assertEquals("svn+ssh://u@host/repo", open("svn+ssh://u@host/repo").repositoryUrl());
    }

    @Test
    void theRevisionIsHeadOrADecimalAndTheWorkspaceNameIsAPathSafeUuid() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnBuildOpen("r1", CONFIG_ID, 1, "svn://host/repo", "main", null, "true", 60_000));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnBuildOpen("r1", "../escape", 1, "svn://host/repo", null, null, "true", 60_000));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnBuildOpen("r1", CONFIG_ID, 0, "svn://host/repo", null, null, "true", 60_000));
        assertEquals(
                "HEAD",
                new SvnBuildOpen("r1", CONFIG_ID, 1, "svn://host/repo", "HEAD", null, "true", 60_000).revision());
    }

    @Test
    void theFrameCodeIsSixtyThree() {
        assertEquals(63, MsgType.SVN_BUILD_OPEN.code());
        assertEquals(MsgType.SVN_BUILD_OPEN, MsgType.fromCode(63));
    }

    private static SvnBuildOpen open(String url) {
        return new SvnBuildOpen("r1", CONFIG_ID, 1, url, null, null, "true", 60_000);
    }
}
