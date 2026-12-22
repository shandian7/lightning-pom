package com.lightningpom.core.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class SvnUrlsTest {

    @Test
    void theSupportedSchemesNormalizeOnlyTheHostAndScheme() {
        assertEquals("https://svn.example.com/Acme/Trunk", SvnUrls.require(" https://SVN.Example.com/Acme/Trunk "));
        assertEquals("svn://svn.example.com/acme/trunk", SvnUrls.require("svn://SVN.Example.com/acme/trunk"));
        assertEquals(
                "svn+ssh://Deploy@svn.example.com/acme/trunk",
                SvnUrls.require("svn+ssh://Deploy@SVN.Example.com/acme/trunk"));
    }

    @Test
    void credentialsQueriesAndLocalSchemesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> SvnUrls.require("https://u:p@svn.example.com/a"));
        assertThrows(IllegalArgumentException.class, () -> SvnUrls.require("svn+ssh://u:p@svn.example.com/a"));
        assertThrows(IllegalArgumentException.class, () -> SvnUrls.require("file:///tmp/repo"));
        assertThrows(IllegalArgumentException.class, () -> SvnUrls.require("https://svn.example.com/a?x=1"));
        assertThrows(IllegalArgumentException.class, () -> SvnUrls.require("https://svn.example.com/a b"));
        assertThrows(IllegalArgumentException.class, () -> SvnUrls.require("https:///no-host"));
    }
}
