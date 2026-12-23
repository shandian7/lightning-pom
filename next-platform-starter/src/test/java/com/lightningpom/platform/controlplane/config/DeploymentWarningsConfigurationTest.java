package com.lightningpom.platform.controlplane.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.mock.env.MockEnvironment;

class DeploymentWarningsConfigurationTest {

    private final ListAppender<ILoggingEvent> capture = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(DeploymentWarningsConfiguration.class);

    @BeforeEach
    void attachCapture() {
        capture.start();
        logger.addAppender(capture);
    }

    @AfterEach
    void detachCapture() {
        logger.detachAppender(capture);
        capture.stop();
    }

    private List<ILoggingEvent> run(String url) {
        capture.list.clear();
        MockEnvironment environment = new MockEnvironment().withProperty("spring.datasource.url", url);
        new DeploymentWarningsConfiguration.DatabaseTlsWarning(environment).run(new DefaultApplicationArguments());
        return capture.list;
    }

    @Test
    void aMysqlUrlWithoutTlsWarnsAndNamesTheFix() {
        List<ILoggingEvent> events = run("jdbc:mysql://127.0.0.1:3306/lightningpom?useSSL=false");

        assertEquals(1, events.size(), "a plaintext cluster URL must be warned about once");
        assertEquals(Level.WARN, events.getFirst().getLevel());
        assertTrue(events.getFirst().getFormattedMessage().contains("sslMode=VERIFY_IDENTITY"));
    }

    @Test
    void aMysqlUrlWithSslModeIsSilent() {
        assertTrue(
                run("jdbc:mysql://db:3306/lightningpom?sslMode=VERIFY_IDENTITY").isEmpty());
        assertTrue(run("jdbc:mysql://db:3306/lightningpom?sslMode=REQUIRED").isEmpty());
        assertTrue(run("jdbc:mysql://db:3306/lightningpom?useSSL=true").isEmpty());
    }

    @Test
    void theStandaloneSqliteUrlIsSilent() {
        assertTrue(run("jdbc:sqlite:lightningpom.db").isEmpty());
    }
}
