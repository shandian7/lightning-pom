package com.lightningpom.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.AssetFileGateway;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The read routes of the asset file manager against a real SFTP server: list, text, download, and the chain
 * row each read leaves.
 *
 * <p>The server is a real one because the things worth checking are its answers: a missing path, a link, a
 * file past the text ceiling. The authorization checks are here rather than in a unit test because the route
 * is the thing that must refuse an observer before any connection is opened.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret",
            "lightningpom.asset.credential-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
class AssetFileApiTest {

    private static final String DATABASE = "target/asset-file-api-test-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "sre_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String SFTP_SECRET = "sftp-secret";
    private static final String HELLO = "hello over sftp\n";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private JdbcTemplate jdbc;

    private static SshServer sshServer;
    private static Path root;

    @BeforeAll
    static void startAnSftpServer() throws IOException {
        root = Files.createTempDirectory("asset-file-api");
        Files.writeString(root.resolve("hello.txt"), HELLO, StandardCharsets.UTF_8);
        Files.createDirectories(root.resolve("dir"));
        Files.writeString(root.resolve("dir/nested.txt"), "nested\n", StandardCharsets.UTF_8);
        Files.writeString(
                root.resolve("big.txt"), "a".repeat(AssetFileGateway.MAX_TEXT_BYTES + 1), StandardCharsets.UTF_8);
        Files.write(root.resolve("binary.bin"), new byte[] {'a', 0, 'b'});
        Files.createSymbolicLink(root.resolve("link.txt"), root.resolve("hello.txt"));

        sshServer = SshServer.setUpDefaultServer();
        sshServer.setHost("127.0.0.1");
        sshServer.setPort(0);
        sshServer.setKeyPairProvider(
                new SimpleGeneratorHostKeyProvider(Path.of("target/asset-file-api-ssh-" + UUID.randomUUID() + ".ser")));
        sshServer.setPasswordAuthenticator((username, password, session) -> SFTP_SECRET.equals(password));
        sshServer.setSubsystemFactories(List.of(new SftpSubsystemFactory()));
        sshServer.setFileSystemFactory(new VirtualFileSystemFactory(root));
        sshServer.start();
    }

    @AfterAll
    static void stopTheSftpServer() throws IOException {
        if (sshServer != null) {
            sshServer.stop(true);
        }
        if (root != null) {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    @Test
    void anOwnerBrowsesReadsAndDownloadsAndEveryReadLeavesAChainRow() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String id = createAsset(admin, "files-owner");

        String listing = mvc.perform(get("/api/v1/assets/{id}/files", id).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.path").value("/"))
                .andExpect(jsonPath("$.parent").value(Matchers.nullValue()))
                .andReturn()
                .getResponse()
                .getContentAsString();
        List<String> names = JsonPath.read(listing, "$.entries[*].name");
        assertTrue(names.contains("hello.txt"), names.toString());
        assertTrue(names.contains("dir"), names.toString());
        assertEquals("dir", names.getFirst(), "directories are listed first");

        String text = mvc.perform(
                        get("/api/v1/assets/{id}/files/text", id).session(admin).param("path", "/hello.txt"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value(HELLO))
                .andExpect(jsonPath("$.size").value(HELLO.getBytes(StandardCharsets.UTF_8).length))
                .andExpect(jsonPath("$.sha256").value(hex(HELLO.getBytes(StandardCharsets.UTF_8))))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertTrue(text.contains("\"path\":\"/hello.txt\""), text);

        byte[] bytes = mvc.perform(get("/api/v1/assets/{id}/files/content", id)
                        .session(admin)
                        .param("path", "/hello.txt"))
                .andExpect(status().isOk())
                .andExpect(result -> assertEquals(
                        hex(HELLO.getBytes(StandardCharsets.UTF_8)),
                        result.getResponse().getHeader("X-File-Sha256")))
                .andReturn()
                .getResponse()
                .getContentAsByteArray();
        assertArrayEquals(HELLO.getBytes(StandardCharsets.UTF_8), bytes);

        List<String> details = jdbc.queryForList(
                "SELECT detail FROM audit_event WHERE action = 'file.download' AND target = ? ORDER BY seq",
                String.class,
                "asset/" + id);
        assertEquals(2, details.size(), details.toString());
        assertTrue(
                details.stream()
                        .allMatch(detail -> detail.contains("path=/hello.txt")
                                && detail.contains("outcome=ok")
                                && detail.contains("bytes=" + HELLO.length())),
                details.toString());
        assertTrue(
                details.stream().noneMatch(detail -> detail.contains("hello over sftp")),
                "the chain records the path and the numbers, never the content: " + details);
    }

    @Test
    void theTextRulesAndMissingPathsAnswerWithTheirOwnRefusals() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String id = createAsset(admin, "files-refusals");

        mvc.perform(get("/api/v1/assets/{id}/files/text", id).session(admin).param("path", "/big.txt"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/assets/{id}/files/text", id).session(admin).param("path", "/binary.bin"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/assets/{id}/files/text", id).session(admin).param("path", "/link.txt"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.error").value(Matchers.containsString("symbolic link")));
        mvc.perform(get("/api/v1/assets/{id}/files/text", id).session(admin).param("path", "relative.txt"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/assets/{id}/files", id).session(admin).param("path", "/no-such-directory"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        List<String> details = jdbc.queryForList(
                "SELECT detail FROM audit_event WHERE action = 'file.download' AND target = ? ORDER BY seq",
                String.class,
                "asset/" + id);
        // Three, not four: the relative path is refused before any connection is opened, so it never becomes
        // an operation on the host and does not enter the chain. A malformed request must not be able to append.
        assertEquals(3, details.size(), details.toString());
        assertTrue(
                details.stream().allMatch(detail -> detail.contains("outcome=failed") && detail.contains("reason=")),
                details.toString());
    }

    @Test
    void anOperatorEditsTextUnderTheDigestItReadAndAStaleDigestIs409() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String id = createAsset(admin, "files-write");

        String read = mvc.perform(
                        get("/api/v1/assets/{id}/files/text", id).session(admin).param("path", "/dir/nested.txt"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String sha = JsonPath.read(read, "$.sha256");

        mvc.perform(put("/api/v1/assets/{id}/files/text", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/dir/nested.txt\",\"content\":\"edited\\n\",\"expectedSha256\":\"" + sha
                                + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.path").value("/dir/nested.txt"))
                .andExpect(jsonPath("$.size").value(7))
                .andExpect(jsonPath("$.sha256").value(Matchers.not(sha)));

        mvc.perform(get("/api/v1/assets/{id}/files/text", id).session(admin).param("path", "/dir/nested.txt"))
                .andExpect(jsonPath("$.content").value("edited\n"));

        mvc.perform(put("/api/v1/assets/{id}/files/text", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/dir/nested.txt\",\"content\":\"again\\n\",\"expectedSha256\":\"" + sha
                                + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));

        List<String> details = jdbc.queryForList(
                "SELECT detail FROM audit_event WHERE action = 'file.write' AND target = ? ORDER BY seq",
                String.class,
                "asset/" + id);
        assertEquals(2, details.size(), details.toString());
        assertTrue(
                details.getFirst().contains("outcome=ok") && details.getFirst().contains("bytes=7"),
                details.toString());
        assertTrue(details.get(1).contains("outcome=failed reason=conflict"), details.toString());
        assertTrue(details.stream().noneMatch(detail -> detail.contains("edited")), details.toString());
    }

    @Test
    void anUploadCreatesAndOnlyReplacesWhenAsked() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String id = createAsset(admin, "files-upload");
        byte[] first = "from upload\n".getBytes(StandardCharsets.UTF_8);

        mvc.perform(multipart("/api/v1/assets/{id}/files", id)
                        .file(new MockMultipartFile("file", "note.txt", "text/plain", first))
                        .param("path", "/note.txt")
                        .session(admin)
                        .with(csrf()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.path").value("/note.txt"))
                .andExpect(jsonPath("$.size").value(first.length))
                .andExpect(jsonPath("$.sha256").value(hex(first)));

        mvc.perform(multipart("/api/v1/assets/{id}/files", id)
                        .file(new MockMultipartFile("file", "note.txt", "text/plain", first))
                        .param("path", "/note.txt")
                        .session(admin)
                        .with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));

        byte[] second = "replaced\n".getBytes(StandardCharsets.UTF_8);
        mvc.perform(multipart("/api/v1/assets/{id}/files", id)
                        .file(new MockMultipartFile("file", "note.txt", "text/plain", second))
                        .param("path", "/note.txt")
                        .param("replace", "true")
                        .session(admin)
                        .with(csrf()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sha256").value(hex(second)));

        mvc.perform(get("/api/v1/assets/{id}/files/text", id).session(admin).param("path", "/note.txt"))
                .andExpect(jsonPath("$.content").value("replaced\n"));

        List<String> details = jdbc.queryForList(
                "SELECT detail FROM audit_event WHERE action = 'file.upload' AND target = ? ORDER BY seq",
                String.class,
                "asset/" + id);
        assertEquals(3, details.size(), details.toString());
        assertTrue(
                details.getFirst().contains("outcome=ok") && details.getFirst().contains("replace=false"),
                details.toString());
        assertTrue(details.get(1).contains("outcome=failed reason=conflict"), details.toString());
        assertTrue(
                details.get(2).contains("outcome=ok") && details.get(2).contains("replace=true"), details.toString());
    }

    @Test
    void mkdirRenameAndDeleteKeepTheirGuardsAndWriteTheirOwnVerbs() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String id = createAsset(admin, "files-structure");

        mvc.perform(post("/api/v1/assets/{id}/files/mkdir", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/sandbox\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.path").value("/sandbox"));
        mvc.perform(post("/api/v1/assets/{id}/files/mkdir", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/sandbox\"}"))
                .andExpect(status().isConflict());

        mvc.perform(post("/api/v1/assets/{id}/files/rename", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/sandbox\",\"newName\":\"renamed\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/assets/{id}/files/rename", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/renamed\",\"newName\":\"hello.txt\"}"))
                .andExpect(status().isConflict());

        mvc.perform(delete("/api/v1/assets/{id}/files", id)
                        .session(admin)
                        .with(csrf())
                        .param("path", "/renamed"))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/api/v1/assets/{id}/files", id)
                        .session(admin)
                        .with(csrf())
                        .param("path", "/renamed")
                        .param("recursive", "true"))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/v1/assets/{id}/files", id)
                        .session(admin)
                        .with(csrf())
                        .param("path", "/")
                        .param("recursive", "true"))
                .andExpect(status().isBadRequest());

        assertEquals(2, count("file.mkdir", id), "one created, one refused");
        assertEquals(2, count("file.rename", id), "one renamed, one refused");
        assertEquals(3, count("file.delete", id), "one refused for no recursive, one removed, one refused at /");
    }

    @Test
    void extractAndCompressWriteTheirOwnVerbsAndCounts() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String id = createAsset(admin, "files-archive");

        Path archive = root.resolve("archive-bundle.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("one.txt"));
            zip.write("one".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("nested/two.txt"));
            zip.write("two".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        mvc.perform(post("/api/v1/assets/{id}/files/mkdir", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/archive-unpacked\"}"))
                .andExpect(status().isCreated());

        mvc.perform(post("/api/v1/assets/{id}/files/extract", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/archive-bundle.zip\",\"targetPath\":\"/archive-unpacked\","
                                + "\"replace\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.files").value(2))
                .andExpect(jsonPath("$.bytes").value(6));

        mvc.perform(get("/api/v1/assets/{id}/files/text", id)
                        .session(admin)
                        .param("path", "/archive-unpacked/nested/two.txt"))
                .andExpect(jsonPath("$.content").value("two"));

        mvc.perform(post("/api/v1/assets/{id}/files/compress", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paths\":[\"/archive-unpacked/one.txt\",\"/archive-unpacked/nested\"],"
                                + "\"targetPath\":\"/archive-packed.zip\",\"replace\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.path").value("/archive-packed.zip"))
                .andExpect(jsonPath("$.size").isNumber())
                .andExpect(jsonPath("$.sha256").isString());

        assertEquals(1, count("file.extract", id));
        assertEquals(1, count("file.compress", id));
        String extractDetail = jdbc.queryForObject(
                "SELECT detail FROM audit_event WHERE action = 'file.extract' AND target = ?",
                String.class,
                "asset/" + id);
        assertTrue(extractDetail.contains("files=2") && extractDetail.contains("bytes=6"), extractDetail);
        String compressDetail = jdbc.queryForObject(
                "SELECT detail FROM audit_event WHERE action = 'file.compress' AND target = ?",
                String.class,
                "asset/" + id);
        assertTrue(compressDetail.contains("format=zip") && compressDetail.contains("replace=false"), compressDetail);
    }

    @Test
    void chmodChangesTheModeAndEveryAttemptIsOneRowCarryingTheMode() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String id = createAsset(admin, "files-chmod");
        byte[] body = "mode me\n".getBytes(StandardCharsets.UTF_8);
        mvc.perform(multipart("/api/v1/assets/{id}/files", id)
                        .file(new MockMultipartFile("file", "mode.txt", "text/plain", body))
                        .param("path", "/mode.txt")
                        .session(admin)
                        .with(csrf()))
                .andExpect(status().isCreated());

        mvc.perform(post("/api/v1/assets/{id}/files/chmod", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/mode.txt\",\"mode\":\"0600\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/assets/{id}/files/text", id).session(admin).param("path", "/mode.txt"))
                .andExpect(jsonPath("$.mode").value("0600"));

        // A malformed mode stops before the host, so it writes no row; the three reachable refusals do.
        mvc.perform(post("/api/v1/assets/{id}/files/chmod", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/mode.txt\",\"mode\":\"777\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(post("/api/v1/assets/{id}/files/chmod", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/mode.txt\",\"mode\":\"8777\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(post("/api/v1/assets/{id}/files/chmod", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/\",\"mode\":\"0644\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(post("/api/v1/assets/{id}/files/chmod", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/link.txt\",\"mode\":\"0644\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.error").value(Matchers.containsString("symbolic link")));
        mvc.perform(post("/api/v1/assets/{id}/files/chmod", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/no-such-file\",\"mode\":\"0644\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        MockHttpSession observer = accountWithRole("file-chmod-observer", "observer-secret", Role.OBSERVER);
        mvc.perform(post("/api/v1/assets/{id}/files/chmod", id)
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/mode.txt\",\"mode\":\"0644\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        List<String> details = jdbc.queryForList(
                "SELECT detail FROM audit_event WHERE action = 'file.chmod' AND target = ? ORDER BY seq",
                String.class,
                "asset/" + id);
        assertEquals(4, details.size(), details.toString());
        assertTrue(
                details.getFirst().contains("path=/mode.txt")
                        && details.getFirst().contains("outcome=ok")
                        && details.getFirst().contains("mode=0600"),
                details.toString());
        assertTrue(details.get(1).contains("outcome=failed reason=invalid"), details.toString());
        assertTrue(details.get(2).contains("outcome=failed reason=invalid"), details.toString());
        assertTrue(details.get(3).contains("outcome=failed reason=not_found"), details.toString());
        assertTrue(
                details.stream().noneMatch(detail -> detail.contains("mode me")),
                "the chain records the path and the mode, never the content: " + details);
    }

    @Test
    void anUnprobedAssetRefusesEveryFileVerbWith409BeforeAnyConnection() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String id = createAssetWithoutProbing(admin, "files-unpinned");

        mvc.perform(get("/api/v1/assets/{id}/files", id).session(admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HOST_KEY_UNPINNED"));
        mvc.perform(get("/api/v1/assets/{id}/files/text", id).session(admin).param("path", "/hello.txt"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HOST_KEY_UNPINNED"));
        mvc.perform(put("/api/v1/assets/{id}/files/text", id)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/hello.txt\",\"content\":\"x\\n\",\"expectedSha256\":\"" + "0".repeat(64)
                                + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HOST_KEY_UNPINNED"));

        assertEquals(
                0,
                count("file.download", id) + count("file.write", id),
                "a refusal that never opened a connection must not enter the chain");

        mvc.perform(post("/api/v1/assets/{id}/probe", id).session(admin).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/assets/{id}/files", id).session(admin)).andExpect(status().isOk());
    }

    @Test
    void anObserverIsRefusedAndAnOperatorMayRead() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String id = createAsset(admin, "files-roles");

        MockHttpSession observer = accountWithRole("file-observer", "observer-secret", Role.OBSERVER);
        mvc.perform(get("/api/v1/assets/{id}/files", id).session(observer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(put("/api/v1/assets/{id}/files/text", id)
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"/hello.txt\",\"content\":\"x\",\"expectedSha256\":\"" + "0".repeat(64)
                                + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        MockHttpSession operator = accountWithRole("file-operator", "operator-secret", Role.OPERATOR);
        mvc.perform(get("/api/v1/assets/{id}/files", id).session(operator)).andExpect(status().isOk());
    }

    private int count(String action, String id) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_event WHERE action = ? AND target = ?",
                Integer.class,
                action,
                "asset/" + id);
    }

    @Test
    void anotherTenantsAssetIsNotFound() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String id = createAsset(admin, "files-tenant");

        String tenant = JsonPath.read(
                mvc.perform(post("/api/v1/tenants")
                                .session(admin)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"displayName\":\"plant two\"}"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.tenant");
        mvc.perform(post("/api/v1/tenants/select")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenant + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/assets/{id}/files", id).session(admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    private String createAsset(MockHttpSession session, String name) throws Exception {
        String id = createAssetWithoutProbing(session, name);
        // The file verbs refuse an unpinned asset, so every other test pins the key the way the operator
        // flow does: one probe on the asset they just saved.
        mvc.perform(post("/api/v1/assets/{id}/probe", id).session(session).with(csrf()))
                .andExpect(status().isOk());
        return id;
    }

    private String createAssetWithoutProbing(MockHttpSession session, String name) throws Exception {
        return JsonPath.read(
                mvc.perform(post("/api/v1/assets")
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"" + name + "\",\"host\":\"127.0.0.1\",\"port\":"
                                        + sshServer.getPort() + ",\"username\":\"sftp-user\",\"password\":\""
                                        + SFTP_SECRET + "\"}"))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.id");
    }

    private MockHttpSession accountWithRole(String login, String secret, Role role) throws Exception {
        UUID userId = UUID.randomUUID();
        users.save(
                UserAccount.local(userId, login, login, hasher.hash(secret.toCharArray()), Instant.now()),
                TenantId.STANDALONE,
                Set.of(role),
                Instant.now());
        return signIn(login, secret);
    }

    private MockHttpSession signIn(String loginName, String password) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + loginName + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk());
        return session;
    }

    private static String hex(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder out = new StringBuilder();
        for (byte value : digest) {
            out.append(String.format("%02x", value));
        }
        return out.toString();
    }
}
