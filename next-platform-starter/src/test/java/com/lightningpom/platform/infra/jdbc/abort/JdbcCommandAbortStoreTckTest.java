package com.lightningpom.platform.infra.jdbc.abort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.tck.CommandAbortStoreTck;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The clustered adapter through the same suite as the in-memory one, plus the claim only this layer can make:
 * an instruction filed by one object is read by another over the same engine, which is what "two control
 * planes" means here.
 */
class JdbcCommandAbortStoreTckTest extends CommandAbortStoreTck {

    @TempDir
    static Path dir;

    static SqliteFixture fixture;

    @BeforeAll
    static void migrate() {
        fixture = new SqliteFixture(dir.resolve("command-abort.db"));
    }

    @AfterAll
    static void close() {
        fixture.close();
    }

    @Override
    protected CommandAbortStore freshStore() {
        fixture.jdbc().update("DELETE FROM command_abort");
        return new JdbcCommandAbortStore(fixture.jdbc());
    }

    @Test
    void anInstructionFiledByOneObjectIsConsumedByAnotherOverTheSameEngine() {
        CommandAbortStore filing = freshStore();
        CommandAbortStore driving = new JdbcCommandAbortStore(fixture.jdbc());
        String id = command();

        assertTrue(filing.request(TENANT, AGENT, id, "asked elsewhere", BASE_INSTANT));
        assertEquals(
                "asked elsewhere",
                driving.find(TENANT, id).orElseThrow().reason(),
                "the driver reads what the other instance wrote without the two sharing anything");

        assertTrue(driving.markDelivered(TENANT, id, BASE_INSTANT.plusSeconds(10)));
        assertEquals(
                CommandAbortStore.InstructionState.DELIVERED,
                filing.find(TENANT, id).orElseThrow().state(),
                "the delivery is visible to the instance that filed it, so it does not send the same stop again");
    }
}
