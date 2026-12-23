package com.lightningpom.asset.controlplane.asset;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

class AssetCredentialKeyTest {

    private static final String TEST_KEY = Base64.getEncoder().encodeToString(new byte[32]);

    @Test
    void theClusterProfileRefusesToRunWithoutAKey() {
        MockEnvironment cluster = new MockEnvironment();
        cluster.setActiveProfiles("cluster");

        IllegalStateException failure = assertThrows(
                IllegalStateException.class,
                () -> AssetCredentialKey.resolve(cluster, "", "", "jdbc:sqlite:lightningpom.db"));

        assertTrue(failure.getMessage().contains(AssetCredentialKey.KEY_PROPERTY), failure.getMessage());
    }

    @Test
    void aConfiguredKeyWinsAndIsDecoded() {
        assertArrayEquals(new byte[32], AssetCredentialKey.resolve(new MockEnvironment(), TEST_KEY, "", ""));
    }

    @Test
    void standaloneGeneratesOnceAndThenReadsTheSameFile(@TempDir Path dir) {
        Path file = dir.resolve("asset-credential.key");

        byte[] first = AssetCredentialKey.resolve(new MockEnvironment(), "", file.toString(), "");
        byte[] second = AssetCredentialKey.resolve(new MockEnvironment(), "", file.toString(), "");

        assertEquals(32, first.length);
        assertArrayEquals(first, second, "the second start must read the key the first one wrote");
        assertTrue(Files.isRegularFile(file));
    }

    @Test
    void aKeyThatDecodesToTheWrongLengthIsRefused() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[16]);

        assertThrows(
                IllegalStateException.class, () -> AssetCredentialKey.resolve(new MockEnvironment(), shortKey, "", ""));
    }
}
