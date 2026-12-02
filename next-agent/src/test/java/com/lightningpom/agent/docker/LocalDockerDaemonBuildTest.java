package com.lightningpom.agent.docker;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.DockerUnavailableException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The engine's build verb against a socket this process owns.
 *
 * <p>The request is what this suite measures: the tag the engine is told to write, the Dockerfile path
 * relative to the context, and the fact that the context is a directory rather than a tar the caller built.
 * The answer's two halves are measured too - the progress lines reach the caller as they arrive, and the
 * image id is the one fact a tag cannot give back.
 */
class LocalDockerDaemonBuildTest {

    @Test
    void theBuildCarriesTheTagAndTheDockerfileAndReturnsTheEnginesId(@TempDir Path dir) throws Exception {
        try (Engine engine = Engine.answeringBuild()) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                Files.createDirectories(dir.resolve("docker"));
                Files.writeString(dir.resolve("docker/Dockerfile"), "FROM alpine\n");
                List<String> lines = new CopyOnWriteArrayList<>();

                String imageId = daemon.buildImage(
                        dir, "docker/Dockerfile", "team/app:1.2", 60_000, p -> lines.add(p.status()), () -> false);

                assertEquals("abc123", imageId, "the id is the engine's, not the tag echoed back");
                assertEquals(
                        List.of("Step 1/2 : FROM alpine", "Successfully built abc123"),
                        lines,
                        "progress lines arrive in the engine's order and without the trailing newline");
                String query = engine.queries().get(0);
                assertTrue(query.contains("t=team/app:1.2"), "the tag is the one the configuration named: " + query);
                assertTrue(
                        query.contains("dockerfile=docker/Dockerfile"),
                        "the Dockerfile travels as a path inside the context: " + query);
            }
        }
    }

    @Test
    void aPushCarriesTheTagsOwnPathAndTheCredentialHeader(@TempDir Path dir) throws Exception {
        try (Engine engine = Engine.answeringPush()) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                List<String> lines = new CopyOnWriteArrayList<>();

                daemon.pushImage(
                        "registry.example.com/team/app:1.2",
                        "registry.example.com",
                        new DockerRegistryCredentials("robot", "push-token"),
                        60_000,
                        p -> lines.add(p.status()),
                        () -> false);

                assertEquals(List.of("The push refers to repository", "latest: digest: sha256:abc size: 1"), lines);
                assertTrue(
                        engine.paths().get(0).startsWith("/images/"),
                        engine.paths().get(0));
                assertTrue(
                        engine.paths().get(0).contains("push"),
                        "the engine's push endpoint: " + engine.paths().get(0));
                assertTrue(
                        engine.authHeaders().get(0) != null
                                && !engine.authHeaders().get(0).isBlank(),
                        "the registry credential travels in the engine's auth header");
            }
        }
    }

    @Test
    void anEngineThatAnswersWithAnErrorIsTheUnavailableAnswer(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("Dockerfile"), "FROM alpine\n");
        try (Engine engine = Engine.answeringBuild("{\"error\":\"no space left on device\"}\n")) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                DockerUnavailableException e = assertThrows(
                        DockerUnavailableException.class,
                        () -> daemon.buildImage(dir, "Dockerfile", "team/app", 60_000, p -> {}, () -> false));
                assertTrue(
                        causes(e).contains("no space left"),
                        "the engine's reason stays reachable through the translation: " + causes(e));
            }
        }
    }

    @Test
    void aContextThatIsNotADirectoryIsRefusedBeforeTheEngineIsAsked(@TempDir Path dir) throws Exception {
        try (Engine engine = Engine.answeringBuild()) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                assertThrows(
                        DockerUnavailableException.class,
                        () -> daemon.buildImage(
                                dir.resolve("missing"), "Dockerfile", "team/app", 60_000, p -> {}, () -> false));
                assertTrue(engine.queries().isEmpty(), "nothing was sent to the engine");
            }
        }
    }

    @Test
    void aContextWithoutTheNamedDockerfileIsRefusedBeforeTheEngineIsAsked(@TempDir Path dir) throws Exception {
        try (Engine engine = Engine.answeringBuild()) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                DockerUnavailableException e = assertThrows(
                        DockerUnavailableException.class,
                        () -> daemon.buildImage(dir, "docker/Dockerfile", "team/app", 60_000, p -> {}, () -> false));
                assertTrue(
                        causes(e).contains("Dockerfile does not exist"),
                        "the archive step names the missing file: " + causes(e));
                assertTrue(engine.queries().isEmpty(), "a context that cannot be archived never reaches the engine");
            }
        }
    }

    @Test
    void aCancelledBuildStopsReadingTheEngineStream(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("Dockerfile"), "FROM alpine\n");
        try (Engine engine = Engine.answeringBuild()) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                AtomicBoolean cancelled = new AtomicBoolean(true);
                assertThrows(
                        DockerUnavailableException.class,
                        () -> daemon.buildImage(dir, "Dockerfile", "team/app", 60_000, p -> {}, cancelled::get));
                assertTrue(
                        engine.queries().stream().anyMatch(query -> query.contains("t=team/app")),
                        "the cancellation is the answer to a request the engine did receive: " + engine.queries());
            }
        }
    }

    private static String causes(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable current = failure; current != null; current = current.getCause()) {
            text.append(current.getMessage()).append(' ');
        }
        return text.toString();
    }

    /** One engine that answers a build with two progress lines and an id, or with a refusal. */
    private static final class Engine implements AutoCloseable {

        private final HttpServer server;
        private final List<String> queries = new CopyOnWriteArrayList<>();
        private final List<String> paths = new CopyOnWriteArrayList<>();
        private final List<String> authHeaders = new CopyOnWriteArrayList<>();

        private Engine(HttpServer server) {
            this.server = server;
        }

        static Engine answeringBuild() throws IOException {
            return answeringBuild("{\"stream\":\"Step 1/2 : FROM alpine\\n\"}\n"
                    + "{\"stream\":\"Successfully built abc123\\n\"}\n"
                    + "{\"aux\":{\"ID\":\"sha256:abc123\"}}\n");
        }

        static Engine answeringPush() throws IOException {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            Engine engine = new Engine(server);
            byte[] bytes = ("{\"status\":\"The push refers to repository\"}\n"
                            + "{\"status\":\"latest: digest: sha256:abc size: 1\"}\n")
                    .getBytes(UTF_8);
            server.createContext("/images/", exchange -> {
                engine.paths.add(exchange.getRequestURI().getPath()
                        + "?"
                        + (exchange.getRequestURI().getQuery() == null
                                ? ""
                                : exchange.getRequestURI().getQuery()));
                engine.authHeaders.add(exchange.getRequestHeaders().getFirst("X-Registry-Auth"));
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            server.start();
            return engine;
        }

        static Engine answeringBuild(String body) throws IOException {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            Engine engine = new Engine(server);
            byte[] bytes = body.getBytes(UTF_8);
            server.createContext("/build", exchange -> {
                engine.queries.add(
                        exchange.getRequestURI().getQuery() == null
                                ? ""
                                : exchange.getRequestURI().getQuery());
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            server.start();
            return engine;
        }

        LocalDockerDaemon daemon() {
            DockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder()
                    .withDockerHost("tcp://127.0.0.1:" + server.getAddress().getPort())
                    .build();
            return new LocalDockerDaemon(config);
        }

        List<String> queries() {
            return queries;
        }

        List<String> paths() {
            return paths;
        }

        List<String> authHeaders() {
            return authHeaders;
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
