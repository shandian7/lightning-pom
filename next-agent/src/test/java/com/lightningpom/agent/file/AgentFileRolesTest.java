package com.lightningpom.agent.file;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The serve-only role the build runner plays: its artifact root is readable over the pull frames, and the
 * same session never accepts a push.
 *
 * <p>The distinction is not cosmetic. The runner's data directory also holds build workspaces and its
 * identity; a role that advertised a write into any of it would be a file manager nobody configured.
 */
class AgentFileRolesTest {

    @Test
    void aServingRoleAdvertisesFilesAndRefusesPush(@TempDir Path dir) {
        FileRoots roots = FileRoots.parse("artifacts=" + dir.toAbsolutePath(), FileRoots.DEFAULT_MAX_FILE_BYTES);

        AgentFileRoles roles = AgentFileRoles.serving(roots, dir);

        assertTrue(roles.advertisesFiles(), "the control plane only pulls when HELLO says files");
        assertTrue(roles.serves().canServeFiles());
        assertFalse(roles.receives().canAcceptFiles(), "a runner's artifact root is read-only over this session");
    }
}
